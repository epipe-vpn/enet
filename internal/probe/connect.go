package probe

import (
	"context"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"time"

	"github.com/coder/websocket"
	"google.golang.org/protobuf/proto"

	"github.com/epipe-vpn/enet/internal/api"
)

const wsEndpoint = "probe"

// ConnectServer dials wss://server/probe. The host stays as given (it is not
// pre-resolved) so TLS SNI and certificate verification match the domain name.
func ConnectServer(ctx context.Context, server, token string, timeout time.Duration, tls bool) (*websocket.Conn, error) {
	host, port, err := net.SplitHostPort(server)
	if err != nil {
		return nil, fmt.Errorf("invalid server address %q: %w", server, err)
	}
	if host == "" || port == "" {
		return nil, fmt.Errorf("invalid server address %q", server)
	}

	scheme := "wss"
	if !tls {
		scheme = "ws"
	}

	u := url.URL{
		Scheme: scheme,
		Host:   net.JoinHostPort(host, port),
		Path:   "/" + wsEndpoint,
	}

	var opts *websocket.DialOptions
	if token != "" {
		opts = &websocket.DialOptions{
			HTTPHeader: http.Header{
				"Authorization": {"Bearer " + token},
			},
		}
	}

	if timeout > 0 {
		var cancel context.CancelFunc
		ctx, cancel = context.WithTimeout(ctx, timeout)
		defer cancel()
	}

	conn, _, err := websocket.Dial(ctx, u.String(), opts)
	if err != nil {
		return nil, fmt.Errorf("connect to %s: %w", u.Host, err)
	}

	hello := NewHello()
	data, err := proto.Marshal(&api.Envelope{
		Payload: &api.Envelope_Hello{Hello: &hello},
	})
	if err != nil {
		_ = conn.Close(websocket.StatusInternalError, "hello failed")
		return nil, fmt.Errorf("send hello: %w", err)
	}
	if err := conn.Write(ctx, websocket.MessageBinary, data); err != nil {
		_ = conn.Close(websocket.StatusInternalError, "hello failed")
		return nil, fmt.Errorf("send hello: %w", err)
	}

	return conn, nil
}
