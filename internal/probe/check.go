package probe

import (
	"context"
	"fmt"
	"os"
	"time"

	"github.com/mamutrahal269/v2sort/proxy"
	"github.com/mamutrahal269/v2sort/urlconv"
	"github.com/xtls/xray-core/core"
	"github.com/xtls/xray-core/infra/conf"
	_ "github.com/xtls/xray-core/main/distro/all"

	"github.com/epipe-vpn/enet/internal/api"
)

const testURL = "https://www.gstatic.com/generate_204"

func RunCheck(ctx context.Context, chk *api.Check) *api.CheckResult {
	res := &api.CheckResult{Id: chk.Id}

	outbounds, _, errs := urlconv.BuildAll([]string{chk.Target}, 1)
	if len(errs) > 0 {
		res.Error = fmt.Sprintf("parse target: %v", errs[0].Second)
		return res
	}

	cfg := &conf.Config{
		LogConfig: &conf.LogConfig{
			AccessLog: os.DevNull,
			ErrorLog:  os.DevNull,
			LogLevel:  "none",
		},
		OutboundConfigs: outbounds,
	}
	oldStdout := os.Stdout
	os.Stdout, _ = os.OpenFile(os.DevNull, os.O_WRONLY, 0)
	coreCfg, err := cfg.Build()
	os.Stdout = oldStdout
	if err != nil {
		res.Error = fmt.Sprintf("build xray config: %v", err)
		return res
	}
	inst, err := core.New(coreCfg)
	if err != nil {
		res.Error = fmt.Sprintf("create xray instance: %v", err)
		return res
	}
	if err := inst.Start(); err != nil {
		inst.Close()
		res.Error = fmt.Sprintf("start xray: %v", err)
		return res
	}
	defer inst.Close()

	m, err := proxy.UrlTest(inst, outbounds[0].Tag, testURL, 5*time.Second)
	if err != nil {
		res.Error = fmt.Sprintf("test request: %v", err)
		return res
	}
	if m.Code < 200 || m.Code >= 300 {
		res.Error = fmt.Sprintf("unexpected status %d", m.Code)
		return res
	}
	res.DurationMs = m.TotalTime.Milliseconds()
	return res
}
