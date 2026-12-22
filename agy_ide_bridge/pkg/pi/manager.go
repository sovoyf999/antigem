// Package pi runs the Pi coding agent (@earendil-works/pi-coding-agent) for the app.
//
// Pi is driven in its RPC mode: one long-lived `pi --mode rpc` child per bridge, speaking
// JSONL on stdin/stdout (docs/rpc.md in the pi package). The bridge is the only client:
//
//   - the app sends a command through POST /api/pi/rpc {"type":"prompt","message":…}; the
//     response of that one command comes back as the HTTP body;
//   - every session event Pi emits (agent_start, message_update, tool_execution_*, …) goes
//     into one sequence-numbered buffer the app follows over /api/pi/ws (?since= replays);
//   - a process that dies is restarted on the next request; chats are resumed with
//     `switch_session` (Pi keeps its own session files).
//
// Unlike OpenCode, Pi does not open a port of its own: RPC mode is stdio only, so there is
// nothing to authenticate between the app and Pi beyond the bridge's own token.
package pi

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"gemini-server/pkg/procgroup"
)

const (
	// startTimeout: a cold `pi` loads its extension tree before it answers; a phone is slow.
	startTimeout = 90 * time.Second
	// maxBufferedEvents: the replay window for /api/pi/ws.
	maxBufferedEvents = 20000
	maxBufferedBytes  = 48 << 20
	// commandTimeout bounds one RPC command's response (a prompt answers at once; it does
	// not wait for the model).
	commandTimeout = 30 * time.Second
)

// errNotInstalled: there is no pi to start.
var errNotInstalled = errors.New("Pi is not installed (install @earendil-works/pi-coding-agent)")

// Manager owns the Pi RPC process and serves /api/pi/.
type Manager struct {
	HomeDir      string
	WorkspaceDir string
	// BinPath is the --pi-bin flag ("" = look it up on PATH).
	BinPath string

	mu      sync.Mutex
	cmd     *exec.Cmd
	stdin   io.WriteCloser
	exited  chan struct{}
	started bool
	startAt time.Time
	logs    []string

	// pending correlates a command id with the response waiting for it.
	pendingMu sync.Mutex
	pending   map[string]chan rpcResponse

	seqMu  sync.Mutex
	events []Event
	seq    int64
	subs   map[chan Event]struct{}

	nextID atomic.Int64
}

// rpcResponse is the `response` record Pi sends for one command.
type rpcResponse struct {
	ID      string          `json:"id,omitempty"`
	Type    string          `json:"type"`
	Command string          `json:"command,omitempty"`
	Success bool            `json:"success"`
	Data    json.RawMessage `json:"data,omitempty"`
	Error   string          `json:"error,omitempty"`
}

// Event is one session event, as buffered for replay and delivered over the WebSocket.
type Event struct {
	Seq  int64           `json:"seq"`
	Type string          `json:"type"`
	Data json.RawMessage `json:"data,omitempty"`
	At   int64           `json:"at"`
}

// NewManager builds the Pi manager. Nothing is started until the first request.
func NewManager(homeDir, workspaceDir, binPath string) *Manager {
	return &Manager{
		HomeDir:      homeDir,
		WorkspaceDir: workspaceDir,
		BinPath:      binPath,
		pending:      make(map[string]chan rpcResponse),
		subs:         make(map[chan Event]struct{}),
	}
}

// bin resolves the pi executable: the flag, then PATH, then the npm global prefix.
func (m *Manager) bin() (string, error) {
	if m.BinPath != "" {
		if _, err := os.Stat(m.BinPath); err == nil {
			return m.BinPath, nil
		}
		return "", fmt.Errorf("%w: %s", errNotInstalled, m.BinPath)
	}
	if p, err := exec.LookPath("pi"); err == nil {
		return p, nil
	}
	for _, c := range []string{
		filepath.Join(m.HomeDir, ".local", "bin", "pi"),
		filepath.Join(m.HomeDir, "usr", "bin", "pi"),
		"/data/data/com.termux/files/usr/bin/pi",
	} {
		if _, err := os.Stat(c); err == nil {
			return c, nil
		}
	}
	return "", errNotInstalled
}

// Start launches `pi --mode rpc` if it is not running. Safe to call repeatedly.
func (m *Manager) Start(ctx context.Context) error {
	m.mu.Lock()
	defer m.mu.Unlock()
	if m.cmd != nil && m.exited != nil {
		select {
		case <-m.exited:
			m.cmd = nil // died; fall through and restart
		default:
			return nil // already running
		}
	}

	bin, err := m.bin()
	if err != nil {
		return err
	}

	args := []string{
		"--mode", "rpc",
		// The bridge owns session continuity: a chat is selected with switch_session.
		"--session-dir", filepath.Join(m.HomeDir, ".pi", "agent", "sessions"),
	}
	cmd := exec.Command(bin, args...)
	cmd.Dir = m.WorkspaceDir
	cmd.Env = append(os.Environ(),
		"PI_CODING_AGENT=true",
		"AI_AGENT=pi",
		"HOME="+m.HomeDir,
	)
	procgroup.Setup(cmd)

	stdin, err := cmd.StdinPipe()
	if err != nil {
		return err
	}
	stdout, err := cmd.StdoutPipe()
	if err != nil {
		return err
	}
	// Diagnostics go to stderr; they are kept for /status, never mixed into the protocol.
	stderr, err := cmd.StderrPipe()
	if err != nil {
		return err
	}
	if err := cmd.Start(); err != nil {
		return err
	}

	exited := make(chan struct{})
	m.cmd = cmd
	m.stdin = stdin
	m.exited = exited
	m.started = true
	m.startAt = time.Now()

	go m.readStdout(stdout, exited)
	go m.readStderr(stderr)
	go func() {
		_ = cmd.Wait()
		close(exited)
		m.mu.Lock()
		if m.exited == exited {
			m.cmd = nil
			m.stdin = nil
			m.started = false
		}
		m.mu.Unlock()
		// Fail every command still waiting: its answer will never come.
		m.pendingMu.Lock()
		for id, ch := range m.pending {
			delete(m.pending, id)
			close(ch)
		}
		m.pendingMu.Unlock()
	}()

	// Wait until it answers a cheap command, so a broken start is reported here.
	probeCtx, cancel := context.WithTimeout(ctx, startTimeout)
	defer cancel()
	if _, err := m.Call(probeCtx, map[string]any{"type": "get_state"}); err != nil {
		terminate(cmd)
		return fmt.Errorf("pi did not answer: %w", err)
	}
	return nil
}

// Call sends one command and waits for its response record.
func (m *Manager) Call(ctx context.Context, command map[string]any) (json.RawMessage, error) {
	m.mu.Lock()
	stdin := m.stdin
	exited := m.exited
	m.mu.Unlock()
	if stdin == nil {
		return nil, errors.New("pi is not running")
	}

	id := fmt.Sprintf("req-%d", m.nextID.Add(1))
	command["id"] = id

	payload, err := json.Marshal(command)
	if err != nil {
		return nil, err
	}
	payload = append(payload, '\n')

	ch := make(chan rpcResponse, 1)
	m.pendingMu.Lock()
	m.pending[id] = ch
	m.pendingMu.Unlock()
	defer func() {
		m.pendingMu.Lock()
		delete(m.pending, id)
		m.pendingMu.Unlock()
	}()

	if _, err := stdin.Write(payload); err != nil {
		return nil, fmt.Errorf("writing to pi: %w", err)
	}

	timer := time.NewTimer(commandTimeout)
	defer timer.Stop()
	select {
	case resp, ok := <-ch:
		if !ok {
			return nil, errors.New("pi exited before answering")
		}
		if !resp.Success {
			if resp.Error != "" {
				return nil, errors.New(resp.Error)
			}
			return nil, errors.New("pi rejected the command")
		}
		return resp.Data, nil
	case <-ctx.Done():
		return nil, ctx.Err()
	case <-timer.C:
		return nil, fmt.Errorf("pi did not answer %q in %s", command["type"], commandTimeout)
	case <-exited:
		return nil, errors.New("pi exited")
	}
}

// readStdout splits the protocol stream on LF and routes each record.
func (m *Manager) readStdout(r io.Reader, exited <-chan struct{}) {
	scanner := bufio.NewScanner(r)
	scanner.Buffer(make([]byte, 64<<10), 16<<20)
	for scanner.Scan() {
		line := strings.TrimSuffix(scanner.Text(), "\r")
		if strings.TrimSpace(line) == "" {
			continue
		}
		var head struct {
			Type string `json:"type"`
		}
		if err := json.Unmarshal([]byte(line), &head); err != nil {
			continue // not a protocol record; nothing to do with it
		}
		if head.Type == "response" {
			var resp rpcResponse
			if err := json.Unmarshal([]byte(line), &resp); err != nil {
				continue
			}
			m.pendingMu.Lock()
			ch, ok := m.pending[resp.ID]
			if ok {
				delete(m.pending, resp.ID)
			}
			m.pendingMu.Unlock()
			if ok {
				ch <- resp
			}
			continue
		}
		m.broadcast(head.Type, json.RawMessage(line))
	}
}

// readStderr keeps the last lines of diagnostics for /status.
func (m *Manager) readStderr(r io.Reader) {
	scanner := bufio.NewScanner(r)
	scanner.Buffer(make([]byte, 32<<10), 1<<20)
	for scanner.Scan() {
		m.mu.Lock()
		m.logs = append(m.logs, scanner.Text())
		if len(m.logs) > 200 {
			m.logs = m.logs[len(m.logs)-200:]
		}
		m.mu.Unlock()
	}
}

// broadcast numbers one event and hands it to every subscriber.
func (m *Manager) broadcast(kind string, raw json.RawMessage) {
	m.seqMu.Lock()
	m.seq++
	ev := Event{Seq: m.seq, Type: kind, Data: raw, At: time.Now().UnixMilli()}
	m.events = append(m.events, ev)
	// Trim by count and, if still big, by bytes.
	if len(m.events) > maxBufferedEvents {
		m.events = m.events[len(m.events)-maxBufferedEvents:]
	}
	size := 0
	for i := len(m.events) - 1; i >= 0; i-- {
		size += len(m.events[i].Data)
		if size > maxBufferedBytes {
			m.events = m.events[i+1:]
			break
		}
	}
	subs := make([]chan Event, 0, len(m.subs))
	for ch := range m.subs {
		subs = append(subs, ch)
	}
	m.seqMu.Unlock()

	for _, ch := range subs {
		select {
		case ch <- ev:
		default: // a slow subscriber misses this one rather than stalling the process
		}
	}
}

// Subscribe returns the replay of everything after since plus a live channel. Cancel with Unsubscribe.
func (m *Manager) Subscribe(since int64) ([]Event, chan Event) {
	ch := make(chan Event, 256)
	m.seqMu.Lock()
	var replay []Event
	for _, ev := range m.events {
		if ev.Seq > since {
			replay = append(replay, ev)
		}
	}
	m.subs[ch] = struct{}{}
	m.seqMu.Unlock()
	return replay, ch
}

// Unsubscribe stops delivery to a channel from Subscribe.
func (m *Manager) Unsubscribe(ch chan Event) {
	m.seqMu.Lock()
	delete(m.subs, ch)
	m.seqMu.Unlock()
	close(ch)
}

// Stop ends the process (a running turn ends with it).
func (m *Manager) Stop() {
	m.mu.Lock()
	cmd := m.cmd
	m.mu.Unlock()
	if cmd != nil {
		terminate(cmd)
	}
}

// terminate stops a Pi process tree: SIGTERM to its group, SIGKILL if it lingers.
func terminate(cmd *exec.Cmd) {
	if cmd == nil || cmd.Process == nil {
		return
	}
	procgroup.Terminate(cmd.Process.Pid, false)
	time.AfterFunc(3*time.Second, func() {
		if cmd.ProcessState == nil {
			procgroup.Terminate(cmd.Process.Pid, true)
		}
	})
}
