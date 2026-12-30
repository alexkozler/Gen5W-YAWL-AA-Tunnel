"""The "internet" of the test: HTTP on 8000, an echo on TCP 9001 and on UDP 53 and 9000."""
import socket
import threading


def tcp(port, serve):
    listener = socket.create_server(('0.0.0.0', port), backlog=64)
    while True:
        connection, _ = listener.accept()
        connection.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        threading.Thread(target=guarded, args=(serve, connection), daemon=True).start()


def guarded(serve, connection):
    with connection:
        try:
            serve(connection)
        except OSError:
            pass


def http(connection):
    size = int(connection.recv(4096).split(b' ')[1].strip(b'/') or 0)
    connection.sendall(b'HTTP/1.0 200 OK\r\nContent-Length: %d\r\n\r\n' % size)
    block = b'x' * 65536
    while size > 0:
        connection.sendall(block[:size])
        size -= len(block)


def echo(connection):
    while data := connection.recv(4096):
        connection.sendall(data)


def udp(port):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.bind(('0.0.0.0', port))
    while True:
        data, sender = s.recvfrom(65535)
        s.sendto(data, sender)


for work in ((tcp, 8000, http), (tcp, 9001, echo), (udp, 53), (udp, 9000)):
    threading.Thread(target=work[0], args=work[1:]).start()
print('ready', flush=True)
