package probe

import (
	"runtime"

	"github.com/epipe-vpn/enet/internal/api"
)

func NewHello() api.Hello {
	return api.Hello{
		AppVersion: api.Version,
		Os:         runtime.GOOS,
		Arch:       runtime.GOARCH,
	}
}
