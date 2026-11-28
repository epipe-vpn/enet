package main

import (
	"context"
	"flag"
	"fmt"
	"io"
	"log/slog"
	"os"
	"os/signal"
	"strings"
	"sync"
	"syscall"
	"time"

	"github.com/coder/websocket"
	"google.golang.org/protobuf/proto"

	"github.com/epipe-vpn/enet/internal/api"
	"github.com/epipe-vpn/enet/internal/probe"
)

const defaultJobs = 64

func main() {
	server := flag.String("server", "127.0.0.1:8080", "server host:port")
	token := flag.String("token", "", "auth token")
	timeout := flag.Duration("timeout", 10*time.Second, "connect timeout")
	jobs := flag.Int("jobs", defaultJobs, "max parallel checks")
	insecure := flag.Bool("insecure", false, "connect over ws:// instead of wss://")
	flag.Parse()

	slog.SetDefault(slog.New(&prettyHandler{
		level: slog.LevelInfo,
		color: useColor(),
	}))

	slog.Info(fmt.Sprintf("enet probe %s", api.Version))

	if *jobs < 1 {
		slog.Error("jobs must be positive")
		os.Exit(1)
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	conn, err := probe.ConnectServer(ctx, *server, *token, *timeout, !*insecure)
	if err != nil {
		slog.Error(fmt.Sprintf("connect: %v", err))
		os.Exit(1)
	}
	defer conn.CloseNow()

	slog.Info(fmt.Sprintf("connected to %s", *server))

	go func() {
		ticker := time.NewTicker(25 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-ticker.C:
				pingCtx, cancel := context.WithTimeout(ctx, 10*time.Second)
				err := conn.Ping(pingCtx)
				cancel()
				if err != nil {
					slog.Warn(fmt.Sprintf("ping failed: %v", err))
					conn.CloseNow()
					return
				}
			}
		}
	}()

	sem := make(chan struct{}, *jobs)
	var wg sync.WaitGroup
	var writeMu sync.Mutex

	for {
		_, data, err := conn.Read(ctx)
		if err != nil {
			if ctx.Err() == nil {
				slog.Warn(fmt.Sprintf("connection closed: %v", err))
			} else {
				slog.Info("shutting down")
			}
			break
		}

		var env api.Envelope
		if err := proto.Unmarshal(data, &env); err != nil {
			slog.Warn(fmt.Sprintf("decode envelope: %v", err))
			continue
		}

		chk := env.GetCheck()
		if chk == nil {
			continue
		}

		sem <- struct{}{}
		wg.Go(func() {
			defer func() { <-sem }()

			res := probe.RunCheck(ctx, chk)
			if res.Error != "" {
				slog.Warn(fmt.Sprintf("check %s failed in %dms: %s", chk.Id, res.DurationMs, res.Error))
			} else {
				slog.Info(fmt.Sprintf("check %s completed in %dms", chk.Id, res.DurationMs))
			}

			out, err := proto.Marshal(&api.Envelope{
				Payload: &api.Envelope_Result{Result: res},
			})
			if err != nil {
				slog.Error(fmt.Sprintf("encode result for %s: %v", chk.Id, err))
				return
			}

			writeMu.Lock()
			err = conn.Write(ctx, websocket.MessageBinary, out)
			writeMu.Unlock()
			if err != nil {
				slog.Warn(fmt.Sprintf("write result for %s: %v", chk.Id, err))
			}
		})
	}

	wg.Wait()
}

// prettyHandler prints compact log lines without key=value noise:
//
//	15:04:05 INF connected to probe.example.com:443
type prettyHandler struct {
	mu    sync.Mutex
	level slog.Level
	color bool
}

func (h *prettyHandler) Enabled(_ context.Context, level slog.Level) bool {
	return level >= h.level
}

func (h *prettyHandler) Handle(_ context.Context, record slog.Record) error {
	var b strings.Builder
	b.WriteString(record.Time.Format("15:04:05"))
	b.WriteByte(' ')
	b.WriteString(levelTag(record.Level, h.color))
	b.WriteByte(' ')
	b.WriteString(record.Message)

	record.Attrs(func(attr slog.Attr) bool {
		b.WriteString(" ")
		b.WriteString(attr.Key)
		b.WriteString(": ")
		b.WriteString(attr.Value.String())
		return true
	})
	b.WriteByte('\n')

	h.mu.Lock()
	defer h.mu.Unlock()
	_, err := io.WriteString(os.Stderr, b.String())
	return err
}

func (h *prettyHandler) WithAttrs(_ []slog.Attr) slog.Handler { return h }
func (h *prettyHandler) WithGroup(_ string) slog.Handler      { return h }

func levelTag(level slog.Level, color bool) string {
	var tag, code string
	switch {
	case level >= slog.LevelError:
		tag, code = "ERR", "31"
	case level >= slog.LevelWarn:
		tag, code = "WRN", "33"
	case level >= slog.LevelInfo:
		tag, code = "INF", "32"
	default:
		tag, code = "DBG", "90"
	}
	if !color {
		return tag
	}
	return "\x1b[" + code + "m" + tag + "\x1b[0m"
}

func useColor() bool {
	if os.Getenv("NO_COLOR") != "" {
		return false
	}
	info, err := os.Stderr.Stat()
	return err == nil && info.Mode()&os.ModeCharDevice != 0
}
