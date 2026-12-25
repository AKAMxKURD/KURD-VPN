// Native SoftEther client for KURD VPN: govpn (MIT, pure-Go SoftEther
// SSL-VPN/PACK + gVisor userspace stack) behind a local SOCKS5
// (TCP CONNECT + UDP ASSOCIATE), same contract as every other engine
// in the app. Password comes from KURD_SE_PASSWORD, never argv/logs.
package main

import (
	"context"
	"encoding/binary"
	"errors"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"os"
	"strconv"
	"sync"
	"time"

	"github.com/bclswl0827/govpn"
	"github.com/bclswl0827/govpn/protocols/softether"
)

var session *govpn.Session

func resolve(ctx context.Context, host string) (string, error) {
	if ip := net.ParseIP(host); ip != nil {
		return host, nil
	}
	// Resolve inside the tunnel (DNS to 1.1.1.1 through the session),
	// never with the phone's direct resolver.
	r := &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			return session.DialContext(ctx, "udp", "1.1.1.1:53")
		},
	}
	ips, err := r.LookupIP(ctx, "ip4", host)
	if err != nil || len(ips) == 0 {
		return "", fmt.Errorf("resolve %s: %v", host, err)
	}
	return ips[0].String(), nil
}

func dialTarget(ctx context.Context, network, host string, port int) (net.Conn, error) {
	ip, err := resolve(ctx, host)
	if err != nil {
		return nil, err
	}
	return session.DialContext(ctx, network, net.JoinHostPort(ip, strconv.Itoa(port)))
}

func readAddr(c net.Conn, atyp byte) (string, int, error) {
	var host string
	switch atyp {
	case 1:
		b := make([]byte, 4)
		if _, err := io.ReadFull(c, b); err != nil {
			return "", 0, err
		}
		host = net.IP(b).String()
	case 3:
		lb := make([]byte, 1)
		if _, err := io.ReadFull(c, lb); err != nil {
			return "", 0, err
		}
		b := make([]byte, int(lb[0]))
		if _, err := io.ReadFull(c, b); err != nil {
			return "", 0, err
		}
		host = string(b)
	case 4:
		b := make([]byte, 16)
		if _, err := io.ReadFull(c, b); err != nil {
			return "", 0, err
		}
		host = net.IP(b).String()
	default:
		return "", 0, errors.New("bad atyp")
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(c, pb); err != nil {
		return "", 0, err
	}
	return host, int(binary.BigEndian.Uint16(pb)), nil
}

func reply(c net.Conn, rep byte) {
	_, _ = c.Write([]byte{5, rep, 0, 1, 0, 0, 0, 0, 0, 0})
}

func handle(c net.Conn) {
	defer c.Close()
	_ = c.SetDeadline(time.Now().Add(30 * time.Second))
	head := make([]byte, 2)
	if _, err := io.ReadFull(c, head); err != nil || head[0] != 5 {
		return
	}
	methods := make([]byte, int(head[1]))
	if _, err := io.ReadFull(c, methods); err != nil {
		return
	}
	if _, err := c.Write([]byte{5, 0}); err != nil {
		return
	}
	req := make([]byte, 4)
	if _, err := io.ReadFull(c, req); err != nil || req[0] != 5 {
		return
	}
	host, port, err := readAddr(c, req[3])
	if err != nil {
		reply(c, 1)
		return
	}
	ctx := context.Background()
	switch req[1] {
	case 1: // CONNECT
		dctx, cancel := context.WithTimeout(ctx, 25*time.Second)
		up, err := dialTarget(dctx, "tcp", host, port)
		cancel()
		if err != nil {
			log.Printf("connect %s:%d: %v", host, port, err)
			reply(c, 5)
			return
		}
		defer up.Close()
		reply(c, 0)
		_ = c.SetDeadline(time.Time{})
		done := make(chan struct{}, 2)
		go func() { _, _ = io.Copy(up, c); done <- struct{}{} }()
		go func() { _, _ = io.Copy(c, up); done <- struct{}{} }()
		<-done
	case 3: // UDP ASSOCIATE
		udp, err := net.ListenPacket("udp", "127.0.0.1:0")
		if err != nil {
			reply(c, 1)
			return
		}
		defer udp.Close()
		local := udp.LocalAddr().(*net.UDPAddr)
		resp := []byte{5, 0, 0, 1, 127, 0, 0, 1,
			byte(local.Port >> 8), byte(local.Port)}
		if _, err := c.Write(resp); err != nil {
			return
		}
		_ = c.SetDeadline(time.Time{})
		udpAssociate(c, udp)
	default:
		reply(c, 7)
	}
}

func udpAssociate(ctrl net.Conn, udp net.PacketConn) {
	up, err := session.ListenPacket("udp", ":0")
	if err != nil {
		log.Printf("udp listen in tunnel: %v", err)
		return
	}
	defer up.Close()
	var mu sync.Mutex
	var clientAddr net.Addr
	// Tunnel -> client.
	go func() {
		buf := make([]byte, 65535)
		for {
			n, from, err := up.ReadFrom(buf)
			if err != nil {
				return
			}
			ua, ok := from.(*net.UDPAddr)
			if !ok {
				continue
			}
			mu.Lock()
			dst := clientAddr
			mu.Unlock()
			if dst == nil {
				continue
			}
			ip4 := ua.IP.To4()
			if ip4 == nil {
				continue
			}
			pkt := []byte{0, 0, 0, 1, ip4[0], ip4[1], ip4[2], ip4[3],
				byte(ua.Port >> 8), byte(ua.Port)}
			pkt = append(pkt, buf[:n]...)
			_, _ = udp.WriteTo(pkt, dst)
		}
	}()
	// Client -> tunnel; ends when the control connection closes.
	go func() {
		_, _ = io.Copy(io.Discard, ctrl)
		_ = udp.Close()
		_ = up.Close()
	}()
	buf := make([]byte, 65535)
	for {
		n, from, err := udp.ReadFrom(buf)
		if err != nil {
			return
		}
		if n < 10 || buf[2] != 0 { // frag unsupported
			continue
		}
		mu.Lock()
		clientAddr = from
		mu.Unlock()
		// Parse SOCKS UDP header.
		var host string
		off := 0
		switch buf[3] {
		case 1:
			host = net.IP(buf[4:8]).String()
			off = 8
		case 3:
			l := int(buf[4])
			if n < 5+l+2 {
				continue
			}
			host = string(buf[5 : 5+l])
			off = 5 + l
		case 4:
			if n < 22 {
				continue
			}
			host = net.IP(buf[4:20]).String()
			off = 20
		default:
			continue
		}
		port := int(binary.BigEndian.Uint16(buf[off : off+2]))
		payload := append([]byte(nil), buf[off+2:n]...)
		go func() {
			ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
			defer cancel()
			ip, err := resolve(ctx, host)
			if err != nil {
				return
			}
			dst := &net.UDPAddr{IP: net.ParseIP(ip), Port: port}
			_, _ = up.WriteTo(payload, dst)
		}()
	}
}

func main() {
	server := flag.String("server", "", "SoftEther server hostname/IP")
	port := flag.Int("port", 443, "SoftEther TLS port")
	hub := flag.String("hub", "VPNGATE", "virtual hub name")
	username := flag.String("username", "vpn", "username")
	socks := flag.String("socks", "127.0.0.1:10808", "local SOCKS5 listen")
	address := flag.String("address", "", "static IPv4 prefix, e.g. 192.168.30.10/24")
	gateway := flag.String("gateway", "", "static gateway IPv4")
	serverName := flag.String("server-name", "", "TLS server name")
	insecure := flag.Bool("insecure", false, "skip TLS verification")
	opensslCompat := flag.Bool("openssl-compat", false, "legacy OpenSSL preamble")
	flag.Parse()
	if *server == "" {
		log.Fatal("softether: -server required")
	}
	ctx := context.Background()
	s, err := softether.NewClient(softether.Config{
		Server: *server, Port: *port, Hub: *hub, Username: *username,
		Password: os.Getenv("KURD_SE_PASSWORD"),
		Address: *address, Gateway: *gateway,
		ServerName: *serverName, SkipVerify: *insecure,
		OpenSSLCompat: *opensslCompat,
		Logger: log.New(os.Stderr, "softether: ", log.LstdFlags),
	}).Start(ctx)
	if err != nil {
		log.Fatalf("softether connect: %v", err)
	}
	session = s
	defer session.Close()
	log.Printf("softether connected: %s:%d hub=%s addrs=%v",
		*server, *port, *hub, session.Addresses())
	ln, err := net.Listen("tcp", *socks)
	if err != nil {
		log.Fatalf("socks listen: %v", err)
	}
	log.Printf("socks5 listening on %s", *socks)
	for {
		c, err := ln.Accept()
		if err != nil {
			log.Fatalf("accept: %v", err)
		}
		go handle(c)
	}
}
