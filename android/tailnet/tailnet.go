// Package tailnet incrusta un nodo de Tailscale (tsnet) en el relay de Wakey-Wakey.
//
// La app de Tailscale ya no se instala en Android 7, que es justo lo que suele tener un celular viejo.
// Con este paquete el relay entra a la tailnet por su cuenta, sin VPN del sistema: el nodo vive dentro
// del proceso de la app y solo acepta conexiones en un puerto, que reenvía a 127.0.0.1, donde escucha
// el servidor del relay. Ningún otro puerto del celular queda expuesto a la tailnet.
//
// Se compila con gomobile como biblioteca de Android (ver android/tailnet/README.md).
package tailnet

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"strings"
	"sync"
	"time"

	"tailscale.com/tsnet"
)

// maxConnections limita las conexiones simultáneas que llegan desde la tailnet.
const maxConnections = 8

var (
	mu       sync.Mutex
	server   *tsnet.Server
	listener net.Listener
)

// Start levanta el nodo si no está levantado.
//
//   - dir: carpeta privada de la app donde se guarda el estado del nodo (su llave de Tailscale).
//   - hostname: nombre con el que aparece en la tailnet.
//   - port: puerto que se abre en la tailnet.
//   - forwardPort: puerto de 127.0.0.1 al que se reenvía cada conexión.
//
// Si el nodo no tiene sesión, Status devuelve el estado NeedsLogin y el enlace para autorizarlo.
func Start(dir, hostname string, port, forwardPort int) error {
	mu.Lock()
	defer mu.Unlock()
	if server != nil {
		return nil
	}
	if !validPort(port) || !validPort(forwardPort) {
		return errors.New("puerto inválido")
	}
	if dir == "" || hostname == "" {
		return errors.New("faltan la carpeta o el nombre del nodo")
	}

	s := &tsnet.Server{
		Dir:      dir,
		Hostname: hostname,
		// El enlace de inicio de sesión se lee con Status; el resto del registro se descarta.
		UserLogf: func(string, ...any) {},
	}
	if err := s.Start(); err != nil {
		return err
	}
	ln, err := s.Listen("tcp", fmt.Sprintf(":%d", port))
	if err != nil {
		_ = s.Close()
		return err
	}
	server, listener = s, ln
	go serve(ln, fmt.Sprintf("127.0.0.1:%d", forwardPort))
	return nil
}

// Stop cierra el nodo. El estado guardado se conserva: al volver a llamar a Start no hace falta
// iniciar sesión otra vez.
func Stop() {
	mu.Lock()
	defer mu.Unlock()
	if listener != nil {
		_ = listener.Close()
		listener = nil
	}
	if server != nil {
		_ = server.Close()
		server = nil
	}
}

// Login pide un enlace nuevo para autorizar el nodo (por ejemplo, después de Logout).
func Login() error {
	return withClient(func(ctx context.Context, s *tsnet.Server) error {
		lc, err := s.LocalClient()
		if err != nil {
			return err
		}
		return lc.StartLoginInteractive(ctx)
	})
}

// Logout cierra la sesión del nodo en Tailscale y borra su llave.
func Logout() error {
	return withClient(func(ctx context.Context, s *tsnet.Server) error {
		lc, err := s.LocalClient()
		if err != nil {
			return err
		}
		return lc.Logout(ctx)
	})
}

type status struct {
	// State es el estado de Tailscale: NoState, NeedsLogin, NeedsMachineAuth, Starting, Running o
	// Stopped (también cuando el nodo no está levantado).
	State   string   `json:"state"`
	AuthURL string   `json:"authUrl,omitempty"`
	IPs     []string `json:"ips"`
	DNSName string   `json:"dnsName,omitempty"`
	Error   string   `json:"error,omitempty"`
}

// Status devuelve el estado del nodo en JSON:
// {"state","authUrl","ips":["100.x.y.z"],"dnsName","error"}.
func Status() string {
	st := status{State: "Stopped", IPs: []string{}}
	err := withClient(func(ctx context.Context, s *tsnet.Server) error {
		lc, err := s.LocalClient()
		if err != nil {
			return err
		}
		ps, err := lc.StatusWithoutPeers(ctx)
		if err != nil {
			return err
		}
		st.State = ps.BackendState
		st.AuthURL = ps.AuthURL
		for _, ip := range ps.TailscaleIPs {
			if ip.Is4() {
				st.IPs = append(st.IPs, ip.String())
			}
		}
		if ps.Self != nil {
			st.DNSName = strings.TrimSuffix(ps.Self.DNSName, ".")
		}
		return nil
	})
	if err != nil && !errors.Is(err, errStopped) {
		st.Error = err.Error()
	}
	b, _ := json.Marshal(st)
	return string(b)
}

var errStopped = errors.New("el nodo no está levantado")

func withClient(f func(context.Context, *tsnet.Server) error) error {
	mu.Lock()
	s := server
	mu.Unlock()
	if s == nil {
		return errStopped
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	return f(ctx, s)
}

func validPort(p int) bool { return p > 0 && p <= 65535 }

func serve(ln net.Listener, target string) {
	slots := make(chan struct{}, maxConnections)
	for {
		c, err := ln.Accept()
		if err != nil {
			return
		}
		select {
		case slots <- struct{}{}:
			go func() {
				defer func() { <-slots }()
				forward(c, target)
			}()
		default:
			_ = c.Close()
		}
	}
}

// forward copia en ambos sentidos entre la conexión de la tailnet y el servidor local.
func forward(remote net.Conn, target string) {
	defer remote.Close()
	d := net.Dialer{Timeout: 5 * time.Second}
	local, err := d.Dial("tcp", target)
	if err != nil {
		return
	}
	defer local.Close()

	done := make(chan struct{}, 2)
	pipe := func(dst, src net.Conn) {
		_, _ = io.Copy(dst, src)
		if cw, ok := dst.(interface{ CloseWrite() error }); ok {
			_ = cw.CloseWrite()
		} else {
			_ = dst.Close()
		}
		done <- struct{}{}
	}
	go pipe(local, remote)
	go pipe(remote, local)
	<-done
	<-done
}
