package pi

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

// A Manager with no process: these tests cover the parts that do not need pi installed.

func TestBinReportsNotInstalled(t *testing.T) {
	// An empty PATH and a HOME with no pi under it: the lookup must fail rather than
	// find whatever pi happens to be installed on the machine running the tests.
	t.Setenv("PATH", "")
	m := NewManager("/nonexistent-home", "/nonexistent-workspace", "")
	if _, err := m.bin(); err == nil {
		t.Fatal("bin() must fail when pi is neither on PATH nor under HOME")
	}
}

func TestBinUsesTheFlagWhenItExists(t *testing.T) {
	// /bin/sh exists on every unix CI runner and stands in for the pi binary.
	m := NewManager("/nonexistent-home", "/tmp", "/bin/sh")
	bin, err := m.bin()
	if err != nil {
		t.Fatalf("bin() with an existing flag: %v", err)
	}
	if bin != "/bin/sh" {
		t.Fatalf("bin() = %q, want /bin/sh", bin)
	}
}

func TestBinRejectsAMissingFlag(t *testing.T) {
	m := NewManager("/nonexistent-home", "/tmp", "/nonexistent/pi")
	if _, err := m.bin(); err == nil {
		t.Fatal("a missing --pi-bin path must be an error, not a silent PATH fallback")
	}
}

func TestStatusWithoutAProcess(t *testing.T) {
	t.Setenv("PATH", "")
	m := NewManager("/nonexistent-home", "/tmp", "")
	s := m.status()
	if running, _ := s["running"].(bool); running {
		t.Fatal("a manager that was never started must report running=false")
	}
	if installed, ok := s["installed"].(bool); !ok || installed {
		t.Fatalf("installed must be false when pi is absent, got %v", s["installed"])
	}
}

func TestStatusEndpointIsJSON(t *testing.T) {
	m := NewManager("/nonexistent-home", "/tmp", "")
	rec := httptest.NewRecorder()
	m.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/pi/status", nil))
	if rec.Code != http.StatusOK {
		t.Fatalf("status = %d, want 200", rec.Code)
	}
	var body map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatalf("status body is not JSON: %v", err)
	}
	if _, ok := body["running"]; !ok {
		t.Fatalf("status must carry `running`, got %v", body)
	}
}

func TestUnknownPathIs404(t *testing.T) {
	m := NewManager("/nonexistent-home", "/tmp", "")
	rec := httptest.NewRecorder()
	m.ServeHTTP(rec, httptest.NewRequest(http.MethodGet, "/api/pi/nope", nil))
	if rec.Code != http.StatusNotFound {
		t.Fatalf("unknown path = %d, want 404", rec.Code)
	}
}

func TestRPCRejectsBadInput(t *testing.T) {
	m := NewManager("/nonexistent-home", "/tmp", "")
	cases := []struct {
		name, method, body string
		want               int
	}{
		{"wrong method", http.MethodGet, `{}`, http.StatusMethodNotAllowed},
		{"bad json", http.MethodPost, `{`, http.StatusBadRequest},
		{"no type", http.MethodPost, `{"message":"hi"}`, http.StatusBadRequest},
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			rec := httptest.NewRecorder()
			m.ServeHTTP(rec, httptest.NewRequest(c.method, "/api/pi/rpc", strings.NewReader(c.body)))
			if rec.Code != c.want {
				t.Fatalf("code = %d, want %d (body %s)", rec.Code, c.want, rec.Body.String())
			}
		})
	}
}

// A command sent while pi is not installed must say so, not hang or panic.
func TestRPCReportsAMissingPi(t *testing.T) {
	t.Setenv("PATH", "")
	m := NewManager("/nonexistent-home", "/tmp", "")
	rec := httptest.NewRecorder()
	m.ServeHTTP(rec, httptest.NewRequest(http.MethodPost, "/api/pi/rpc", strings.NewReader(`{"type":"get_state"}`)))
	if rec.Code != http.StatusServiceUnavailable {
		t.Fatalf("code = %d, want 503", rec.Code)
	}
	var body map[string]any
	if err := json.Unmarshal(rec.Body.Bytes(), &body); err != nil {
		t.Fatalf("body is not JSON: %v", err)
	}
	if ok, _ := body["success"].(bool); ok {
		t.Fatal("a missing pi must not report success")
	}
}

func TestSubscribeReplaysAfterSince(t *testing.T) {
	m := NewManager("/nonexistent-home", "/tmp", "")
	m.broadcast("agent_start", json.RawMessage(`{"type":"agent_start"}`))
	m.broadcast("turn_start", json.RawMessage(`{"type":"turn_start"}`))
	m.broadcast("message_start", json.RawMessage(`{"type":"message_start"}`))

	replay, live := m.Subscribe(1)
	defer m.Unsubscribe(live)
	if len(replay) != 2 {
		t.Fatalf("replay after seq 1 = %d events, want 2", len(replay))
	}
	if replay[0].Seq != 2 || replay[1].Seq != 3 {
		t.Fatalf("replay seqs = %d,%d, want 2,3", replay[0].Seq, replay[1].Seq)
	}
}

func TestBroadcastDeliversLiveEvents(t *testing.T) {
	m := NewManager("/nonexistent-home", "/tmp", "")
	_, live := m.Subscribe(0)
	defer m.Unsubscribe(live)

	m.broadcast("agent_end", json.RawMessage(`{"type":"agent_end"}`))
	ev := <-live
	if ev.Type != "agent_end" {
		t.Fatalf("live event type = %q, want agent_end", ev.Type)
	}
}

// A subscriber that never reads must not block the process that broadcasts.
func TestBroadcastDoesNotBlockOnASlowSubscriber(t *testing.T) {
	m := NewManager("/nonexistent-home", "/tmp", "")
	_, live := m.Subscribe(0)
	defer m.Unsubscribe(live)

	done := make(chan struct{})
	go func() {
		for i := 0; i < 2000; i++ {
			m.broadcast("message_update", json.RawMessage(`{"type":"message_update"}`))
		}
		close(done)
	}()
	select {
	case <-done:
	case <-time.After(5 * time.Second):
		t.Fatal("broadcast blocked on a subscriber that does not read")
	}
}
