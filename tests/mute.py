"""A phone that answers the car's hello and then says nothing, as one that is out of reach."""
import socket

listener = socket.create_server(('0.0.0.0', 39831))
kept = []
while True:
    car, _ = listener.accept()
    if car.recv(8) == b'YAWLAA01':
        car.sendall(b'YAWLAA01\0\0\0\0')
    kept.append(car)
