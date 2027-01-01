#!/usr/bin/python3 -I
"""Stands in for the car's ip, iptables, ndc and getprop: keeps their state and writes down every call.

/tmp/delay holds the seconds that a call takes, /tmp/fail the start of a command that fails. What it changes on the TUN is
real, so that the kernel reports it.
"""
import ctypes
import fcntl
import json
import os
import re
import socket
import struct
import sys
import time

name, a = os.path.basename(sys.argv[0]), sys.argv[1:]
STATE = '/tmp/stub.json'
lock = open('/tmp/stub.lock', 'w')
fcntl.flock(lock, fcntl.LOCK_EX)
with open('/tmp/calls.log', 'a') as f:
    f.write('%.3f %s %s\n' % (time.time(), name, ' '.join(a)))
try:
    st = json.load(open(STATE))
except FileNotFoundError:
    st = {'rules': ['0: from all lookup local', '32766: from all lookup main', '32767: from all lookup default'],
          'routes': {'main': ['172.31.77.0/24 dev wlan0 proto kernel scope link']},
          'ipt': {'filter': {'INPUT': [], 'OUTPUT': []}, 'mangle': {'OUTPUT': []}}, 'dns': []}
if os.path.exists('/tmp/delay'):
    time.sleep(float(open('/tmp/delay').read()))
if os.path.exists('/tmp/fail') and ' '.join([name] + a).startswith(open('/tmp/fail').read()):
    print('stub: told to fail')
    sys.exit(1)


def done(rc=0, out=''):
    json.dump(st, open(STATE, 'w'))
    if out:
        print(out)
    sys.exit(rc)


def iptables(a):
    table = 'filter'
    if a[0] == '-t':
        table, a = a[1], a[2:]
    chains, op = st['ipt'][table], a[0]
    if op == '-S':
        wanted = a[1:2] or list(chains)
        if any(c not in chains for c in wanted):
            done(1)
        done(0, '\n'.join(line for c in wanted for line in ['-N ' + c] + ['-A %s %s' % (c, r) for r in chains[c]]))
    c, rest = a[1], a[2:]
    if op == '-N':
        chains[c] = []
        done()
    if c not in chains:
        done(1)
    if op == '-F':
        chains[c] = []
    elif op == '-X':
        del chains[c]
    elif op == '-I':
        at = int(rest.pop(0)) if rest[0].isdigit() else 1
        chains[c].insert(at - 1, ' '.join(rest))
    elif op == '-A':
        chains[c].append(' '.join(rest))
    elif op in ('-C', '-D'):
        if ' '.join(rest) not in chains[c]:
            done(1)
        if op == '-D':
            chains[c].remove(' '.join(rest))
    elif op != '-L':
        done(1, 'stub: ' + ' '.join(sys.argv))
    done()


def address(ip):
    return struct.pack('HH4s8x', socket.AF_INET, 0, socket.inet_aton(ip))


def ip(a):
    s = ' '.join(a)
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    if s.startswith('addr add'):
        fcntl.ioctl(sock, 0x8916, struct.pack('16s16s8x', b'enyawl0', address('198.18.0.1')))
        done()
    if s.startswith('link set'):
        fcntl.ioctl(sock, 0x8922, struct.pack('16si20x', b'enyawl0', 16384))
        flags = struct.unpack('16sH', fcntl.ioctl(sock, 0x8913, struct.pack('16sH22x', b'enyawl0', 0))[:18])[1]
        fcntl.ioctl(sock, 0x8914, struct.pack('16sH22x', b'enyawl0', flags | 1))
        done()
    if s == 'rule show':
        done(0, '\n'.join(sorted(st['rules'], key=lambda r: int(r.split(':')[0]))))
    if a[0] == 'rule':
        value = {k: a[a.index(k) + 1] for k in ('pref', 'lookup', 'from') if k in a}
        rule = '%s: from %s%s lookup %s' % (value['pref'], value.get('from', 'all'), ' iif lo' * ('iif' in a), value['lookup'])
        if a[1] == 'add':
            st['rules'].append(rule)
        elif rule in st['rules']:
            st['rules'].remove(rule)
        else:
            done(2)
        done()
    if a[:2] == ['route', 'get']:
        device = 'wlan0'
        for rule in sorted(st['rules'], key=lambda r: int(r.split(':')[0])):
            way = re.fullmatch(r'\d+: from all (?:iif lo )?lookup (\S+)', rule)
            default = [r for r in st['routes'].get(way.group(1), []) if r.startswith('default ')] if way else []
            if default and not a[2].startswith('172.31'):
                device = re.search(r'dev (\S+)', default[0]).group(1)
                break
        done(0, '%s dev %s src x' % (a[2], device))
    if a[0] == 'route':
        table = a[a.index('table') + 1] if 'table' in a else 'main'
        routes = st['routes'].setdefault(table, [])
        if a[1] == 'show':
            done(0, '\n'.join(routes))
        if a[1] == 'flush':
            routes.clear()
            done()
        route = ' '.join(x for i, x in enumerate(a[2:], 2) if x != 'table' and a[i - 1] != 'table')
        if table == 'main' and route.startswith('default dev enyawl0'):
            route = 'default dev enyawl0 src 198.18.0.1'
            device, zero = ctypes.create_string_buffer(b'enyawl0'), address('0.0.0.0')
            entry = struct.pack('@L16s16s16sHhLPhPLLH', 0, zero, zero, zero, 1, 0, 0, 0, 0, ctypes.addressof(device), 0, 0, 0)
            try:
                fcntl.ioctl(sock, 0x890C if a[1] == 'del' else 0x890B, entry.ljust(120, b'\0'))
            except OSError as e:
                print('stub: route', e, file=sys.stderr)
        if a[1] == 'add' and any(r.split(' dev ')[0] == route.split(' dev ')[0] for r in routes):
            done(2, 'RTNETLINK answers: File exists')
        if a[1] in ('add', 'append'):
            routes.append(route)
        elif a[1] == 'prepend':
            routes.insert(0, route)
        elif route in routes:
            routes.remove(route)
        else:
            done(2)
        done()
    if a[0] == '-4':
        done()
    done(1, 'stub: ' + ' '.join(sys.argv))


def resolver(a):
    """netd of 4.4.2: a range that touches another is refused, and the first is ended of which either end matches."""
    good, bad = '200 0 Resolver command succeeded', '400 0 Resolver command failed (Invalid argument)'
    if a[0] == 'setifaceforuidrange':
        first, last = int(a[2]), int(a[3])
        if any(f <= last and l >= first for _, f, l in st['dns']):
            done(0, bad)
        st['dns'].insert(0, [a[1], first, last])
    elif a[0] == 'clearifaceforuidrange':
        if len(a) != 3:
            done(0, '500 0 Wrong number of arguments to resolver clearifaceforuid')
        match = [e for e in st['dns'] if e[1] == int(a[1]) or e[2] == int(a[2])]
        if not match:
            done(0, bad)
        st['dns'].remove(match[0])
    done(0, good)


if name == 'getprop':
    done(0, 'stopped')
if name == 'ndc':
    resolver(a[1:])
{'iptables': iptables, 'ip': ip}[name](a)
