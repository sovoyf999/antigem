package pi

import (
	"encoding/json"
	"net/http"
	"strconv"
	"strings"
	"time"

	"github.com/gorilla/websocket"
)

var upgrader = websocket.Upgrader{
	CheckOrigin:     func(r *http.Request) bool { return true },
	ReadBufferSize:  64 << 10,
	WriteBufferSize: 64 << 10,
}

// ServeHTTP routes /api/pi/.
//
//	GET  /api/pi/status                      install state, running, started at, recent stderr
//	POST /api/pi/start | /restart | /stop    control the pi process (a running turn ends on stop/restart)
//	POST /api/pi/rpc {"type":…,…}            one RPC command → {"success":true,"data":…} | {"success":false,"error":…}
//	GET  /api/pi/ws?since=N                  WebSocket: every session event, sequence-numbered; ?since= replays
//	POST /api/pi/session {"session_id":…}    switch to a session (resumes a chat saved on disk)
//	POST /api/pi/abort                       stop the running turn
func (m *Manager) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	path := strings.TrimPrefix(r.URL.Path, "/api/pi")
	switch {
	case path == "/ws":
		m.serveWS(w, r)
	case path == "/status":
		m.writeJSON(w, http.StatusOK, m.status())
	case path == "/start":
		if err := m.Start(r.Context()); err != nil {
			m.writeError(w, http.StatusServiceUnavailable, err.Error())
			return
		}
		m.writeJSON(w, http.StatusOK, map[string]any{"success": true, "status": m.status()})
	case path == "/restart":
		m.Stop()
		time.Sleep(300 * time.Millisecond)
		if err := m.Start(r.Context()); err != nil {
			m.writeError(w, http.StatusServiceUnavailable, err.Error())
			return
		}
		m.writeJSON(w, http.StatusOK, map[string]any{"success": true})
	case path == "/stop":
		m.Stop()
		m.writeJSON(w, http.StatusOK, map[string]any{"success": true})
	case path == "/rpc":
		m.serveRPC(w, r)
	case path == "/session":
		m.serveSession(w, r)
	case path == "/abort":
		data, err := m.Call(r.Context(), map[string]any{"type": "abort"})
		if err != nil {
			m.writeError(w, http.StatusBadGateway, err.Error())
			return
		}
		m.writeJSON(w, http.StatusOK, map[string]any{"success": true, "data": json.RawMessage(data)})
	default:
		m.writeError(w, http.StatusNotFound, "unknown /api/pi path: "+path)
	}
}

// serveRPC runs one command the app sent. The command type is whatever Pi documents
// (prompt, steer, abort, get_state, switch_session, set_model, …), so the bridge stays a
// transport and the app owns the protocol.
func (m *Manager) serveRPC(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		m.writeError(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var command map[string]any
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8<<20)).Decode(&command); err != nil {
		m.writeError(w, http.StatusBadRequest, "invalid JSON: "+err.Error())
		return
	}
	kind, _ := command["type"].(string)
	if kind == "" {
		m.writeError(w, http.StatusBadRequest, "missing \"type\"")
		return
	}
	if err := m.Start(r.Context()); err != nil {
		m.writeError(w, http.StatusServiceUnavailable, err.Error())
		return
	}
	data, err := m.Call(r.Context(), command)
	if err != nil {
		m.writeError(w, http.StatusBadGateway, err.Error())
		return
	}
	m.writeJSON(w, http.StatusOK, map[string]any{"success": true, "data": json.RawMessage(data)})
}

// serveSession switches the process to one chat. Pi keeps its sessions on disk; the app
// stores Pi's session id per conversation and asks for it here when a chat is opened.
func (m *Manager) serveSession(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodPost {
		m.writeError(w, http.StatusMethodNotAllowed, "POST only")
		return
	}
	var body struct {
		SessionID string `json:"session_id"`
	}
	if err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20)).Decode(&body); err != nil {
		m.writeError(w, http.StatusBadRequest, "invalid JSON: "+err.Error())
		return
	}
	if err := m.Start(r.Context()); err != nil {
		m.writeError(w, http.StatusServiceUnavailable, err.Error())
		return
	}
	command := map[string]any{"type": "switch_session"}
	if body.SessionID != "" {
		command["sessionId"] = body.SessionID
	}
	data, err := m.Call(r.Context(), command)
	if err != nil {
		m.writeError(w, http.StatusBadGateway, err.Error())
		return
	}
	m.writeJSON(w, http.StatusOK, map[string]any{"success": true, "data": json.RawMessage(data)})
}

// serveWS streams events. The replay from ?since= comes first, then live ones.
func (m *Manager) serveWS(w http.ResponseWriter, r *http.Request) {
	since, _ := strconv.ParseInt(r.URL.Query().Get("since"), 10, 64)
	conn, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return
	}
	defer conn.Close()

	replay, live := m.Subscribe(since)
	defer m.Unsubscribe(live)

	write := func(ev Event) error {
		return conn.WriteJSON(ev)
	}
	for _, ev := range replay {
		if err := write(ev); err != nil {
			return
		}
	}
	// Read side: a client that closes is detected here, and a ping keeps the socket warm.
	done := make(chan struct{})
	go func() {
		defer close(done)
		for {
			if _, _, err := conn.ReadMessage(); err != nil {
				return
			}
		}
	}()
	ping := time.NewTicker(30 * time.Second)
	defer ping.Stop()
	for {
		select {
		case ev, ok := <-live:
			if !ok {
				return
			}
			if err := write(ev); err != nil {
				return
			}
		case <-ping.C:
			if err := conn.WriteMessage(websocket.PingMessage, nil); err != nil {
				return
			}
		case <-done:
			return
		}
	}
}

func (m *Manager) status() map[string]any {
	m.mu.Lock()
	running := m.started
	startedAt := m.startAt
	logs := append([]string(nil), m.logs...)
	m.mu.Unlock()

	bin, binErr := m.bin()
	status := map[string]any{
		"running": running,
		"logs":    logs,
	}
	if binErr == nil {
		status["bin"] = bin
		status["installed"] = true
	} else {
		status["installed"] = false
		status["error"] = binErr.Error()
	}
	if running {
		status["started_at"] = startedAt.UnixMilli()
	}
	m.seqMu.Lock()
	status["last_seq"] = m.seq
	m.seqMu.Unlock()
	return status
}

func (m *Manager) writeJSON(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}

func (m *Manager) writeError(w http.ResponseWriter, code int, message string) {
	m.writeJSON(w, code, map[string]any{"success": false, "error": message})
}
