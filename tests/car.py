"""The car's side of the test, in a container of its own: car.py <traffic | life | silence> <phone> <mute phone>.

The service is the real one with the real network script; ip, iptables and ndc are stub.py. Traffic runs over a real TUN.
"""
import fcntl
import os
import re
import shutil
import signal
import socket
import struct
import subprocess
import sys
import threading
import time

SCENE, PHONE, MUTE = sys.argv[1:4]
INTERNET = '203.0.113.10'
BASE, SYSTEM = '/data/nemesis/apps/yawl.aa.tunnel', '/system/bin'
PREFS = '/data/data/com.yawl.aatunnel.hu/shared_prefs/internet_link.xml'
RUNTIME, LOG = BASE + '/runtime', '/tmp/service.log'
MARKERS = {'dns-owned', 'route-owned', 'firewall-owned', 'registration-owned', 'network-registered'}
failed = 0


def check(what, ok, seen=''):
    global failed
    failed += not ok
    print('%s %s%s' % ('ok  ' if ok else 'FAIL', what, '' if seen == '' else ': %s' % (seen,)), flush=True)


# ---- the car ----

def ioctl(number, fmt, *values):
    with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
        return fcntl.ioctl(s, number, struct.pack(fmt, *values).ljust(40, b'\0'))


def wifi(up):
    flags = struct.unpack('16xH', ioctl(0x8913, '16sH', b'wlan0', 0)[:18])[0]
    ioctl(0x8914, '16sH', b'wlan0', flags | 1 if up else flags & ~1)


def set_up():
    for d in (SYSTEM, RUNTIME, BASE + '/scripts', BASE + '/bin', BASE + '/svc', '/data/system', os.path.dirname(PREFS)):
        os.makedirs(d, exist_ok=True)
    os.symlink('/usr/bin/mksh', SYSTEM + '/sh')
    for tool in ('cat', 'rm', 'sleep', 'ls', 'mkdir', 'chmod'):
        os.symlink('/bin/' + tool, SYSTEM + '/' + tool)
    for tool in ('ip', 'iptables', 'ndc', 'getprop'):
        shutil.copy('/src/tests/stub.py', SYSTEM + '/' + tool)
        os.chmod(SYSTEM + '/' + tool, 0o755)
    for script in ('scripts/network.sh', 'svc/internet.sh'):
        with open('/src/package/' + script, 'rb') as f, open(BASE + '/' + script, 'wb') as out:
            out.write(f.read().replace(b'\r', b''))
    shutil.copy('/built/service', BASE + '/bin/yawl-aa-tunnel')
    with open('/data/system/packages.list', 'w') as f:
        f.write('com.nemesis.manager 10077 0 /data\n')
    open('/tmp/calls.log', 'w').close()
    # The service takes only Wi-Fi interfaces.
    flags = struct.unpack('16xH', ioctl(0x8913, '16sH', b'eth0', 0)[:18])[0]
    ioctl(0x8914, '16sH', b'eth0', flags & ~1)
    ioctl(0x8923, '16s16s', b'eth0', b'wlan0')
    wifi(True)


def settings(enabled=True, aa=False, phone=''):
    with open(PREFS + '.new', 'w') as f:
        f.write('<map>\n<boolean name="enabled" value="%s" />\n<boolean name="require_aa" value="%s" />\n'
                '<string name="phone_ip">%s</string>\n</map>\n' % (str(enabled).lower(), str(aa).lower(), phone))
    os.rename(PREFS + '.new', PREFS)


def calls():
    with open('/tmp/calls.log') as f:
        return sum(1 for line in f if ' getprop ' not in line)


def firewall_and_routes():
    out = subprocess.run([SYSTEM + '/iptables', '-S'], capture_output=True, text=True).stdout
    out += subprocess.run([SYSTEM + '/iptables', '-t', 'mangle', '-S'], capture_output=True, text=True).stdout
    out += subprocess.run([SYSTEM + '/ip', 'rule', 'show'], capture_output=True, text=True).stdout
    return sorted(set(re.findall(r'YAWLAA_\w+|lookup 19[78]', out)))


def nothing_left():
    return not firewall_and_routes() and not MARKERS & set(os.listdir(RUNTIME)) and not os.path.exists('/sys/class/net/enyawl0')


# ---- the service and its app ----

class Service:
    def __init__(self, args=None):
        self.log = open(LOG, 'a')
        self.process = subprocess.Popen(args or [BASE + '/bin/yawl-aa-tunnel', '--run', BASE, PREFS], stdout=self.log,
                                        stderr=self.log)
        self.state, self.told = {}, 0
        until(lambda: tell(b''), 5)
        threading.Thread(target=self.watch, daemon=True).start()

    def watch(self):
        with socket.socket(socket.AF_UNIX) as s:
            s.connect('\0yawl.aa.tunnel')
            s.sendall(b'w')
            text = s.makefile()
            state = {}
            for line in text:
                if line == '\n':
                    self.state, state = state, {}
                    self.told += 1
                else:
                    key, _, value = line.rstrip('\n').partition('=')
                    state[key] = value

    def connected(self):
        return self.state.get('connected') == '1'

    def says(self, title):
        return self.state.get('status') == title

    def wakeups(self, seconds):
        def count():
            with open('/proc/%d/status' % self.process.pid) as f:
                return int(re.search(r'^voluntary_ctxt_switches:\s*(\d+)', f.read(), re.M).group(1))
        before = count()
        time.sleep(seconds)
        return count() - before


def tell(what):
    """The head unit app's one word: l look again, e Android Auto ended."""
    with socket.socket(socket.AF_UNIX) as s:
        try:
            s.connect('\0yawl.aa.tunnel')
        except OSError:
            return False
        s.sendall(what)
        return True


def until(true, seconds):
    """The seconds it took, or None."""
    start = time.time()
    while time.time() - start < seconds:
        if true():
            return round(time.time() - start, 2)
        time.sleep(0.01)
    return None


def phone(what):
    with socket.create_connection((PHONE, 7000)) as s:
        s.sendall(what.encode() + b'\n')


def android_auto():
    """A process with the name of the car's Android Auto and a connection to the phone, which is what the service looks for."""
    return subprocess.Popen(['com.google.android.projection.sink', '-c', 'import socket, time\n'
                             's = socket.create_connection(("%s", 5277))\ntime.sleep(600)' % PHONE], executable='/usr/bin/python3')


# ---- traffic through the tunnel ----

def tunnel(kind):
    s = socket.socket(socket.AF_INET, kind)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, b'enyawl0')
    return s


def new_connection():
    with tunnel(socket.SOCK_STREAM) as s:
        s.settimeout(3)
        try:
            s.connect((INTERNET, 9001))
            s.sendall(b'hello')
            return s.recv(5) == b'hello'
        except OSError:
            return False


def lookups(port, count):
    answered = 0
    for i in range(count):
        with tunnel(socket.SOCK_DGRAM) as s:
            s.settimeout(0.5)
            s.sendto(b'%d' % i, (INTERNET, port))
            try:
                answered += s.recv(100) == b'%d' % i
            except OSError:
                pass
    return answered


def download(size):
    with tunnel(socket.SOCK_STREAM) as s:
        s.settimeout(60)
        s.connect((INTERNET, 8000))
        s.sendall(b'GET /%d HTTP/1.0\r\n\r\n' % size)
        got, start = 0, time.time()
        while data := s.recv(262144):
            got += len(data)
        return got, time.time() - start


def pings(seconds):
    with tunnel(socket.SOCK_STREAM) as s:
        s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        s.settimeout(10)
        s.connect((INTERNET, 9001))
        took, end = [], time.time() + seconds
        while time.time() < end:
            start = time.time()
            s.sendall(b'x' * 32)
            s.recv(64)
            took.append((time.time() - start) * 1000)
            time.sleep(0.01)
        return sorted(took)


# ---- scenes ----

def traffic():
    settings(phone=PHONE)
    start = calls()
    s = Service()
    check('the car calls the phone and the link comes up', until(s.connected, 20) is not None, s.state)
    published = lambda: 'NEMESIS Manager too' in s.state.get('detail', '')
    check('the default route for NEMESIS Manager is published', until(published, 20) is not None, s.state.get('detail'))
    up = time.time()
    print('     commands from the start until then: %d' % (calls() - start))
    check('300 DNS lookups answered', (n := lookups(53, 300)) == 300, n)
    check('a new connection afterwards', new_connection())
    check('300 other datagram exchanges answered', (n := lookups(9000, 300)) == 300, n)
    check('a new connection afterwards', new_connection())
    got, took = download(300_000_000)
    check('300 MB arrive whole', got > 300_000_000, '%.0f Mbit/s' % (got * 8 / took / 1e6))

    time.sleep(2)
    before = calls()
    woken = s.wakeups(12)
    check('no commands while the link is idle', calls() == before, calls() - before)
    check('an idle link wakes the service for heartbeats only', woken <= 8, '%d times in 12 s' % woken)

    with open('/tmp/delay', 'w') as f:
        f.write('0.007')
    quiet = pings(4)
    before, stop = calls(), threading.Event()

    def change_routes():
        while not stop.wait(1):
            wlan = socket.inet_aton('192.0.2.1')
            ioctl(0x8916, '16sHH4s', b'wlan0:1', socket.AF_INET, 0, wlan)      # an address and its route come
            ioctl(0x8916, '16sHH4s', b'wlan0:1', socket.AF_INET, 0, b'\0' * 4)  # and go
    changer = threading.Thread(target=change_routes)
    changer.start()
    p = pings(8)
    stop.set()
    changer.join()
    check('route changes are looked at', calls() > before, '%d commands' % (calls() - before))
    check('small packets do not wait', quiet[len(quiet) // 2] < 10, 'median %.1f ms' % quiet[len(quiet) // 2])
    # Before 0.3.4 each look stopped the traffic for the whole time that its commands took: 164 to 348 ms here.
    check('and do not hold up traffic', p[-1] < max(100, 2 * quiet[-1]), 'median %.1f ms, longest %.0f ms; without changes %.1f and %.0f ms'
          % (p[len(p) // 2], p[-1], quiet[len(quiet) // 2], quiet[-1]))
    os.rename('/tmp/delay', '/tmp/delay.off')
    time.sleep(2)
    before = calls()
    time.sleep(3)
    check('the looks end with the changes', calls() == before, calls() - before)

    # The stock routes change and NEMESIS Manager cannot be found: publishing has to be given up, once.
    os.rename('/data/system/packages.list', '/data/system/packages.off')
    subprocess.run([SYSTEM + '/ip', 'route', 'add', '192.0.2.0/24', 'dev', 'wlan0', 'table', 'main'], check=True)
    ioctl(0x8916, '16sHH4s', b'wlan0:1', socket.AF_INET, 0, socket.inet_aton('192.0.2.1'))
    given_up = until(lambda: 'cannot use it now' in s.state.get('detail', ''), 10)
    time.sleep(1)
    before = calls()
    time.sleep(3)
    check('a default route that cannot be published is given up without a loop', given_up is not None and calls() == before,
          '%s, then %d commands' % (s.state.get('detail'), calls() - before))
    check('the link goes on', s.connected() and new_connection())

    time.sleep(max(0, 26 - (time.time() - up)))
    told = s.told
    phone('stop')
    until(lambda: s.told > told, 5)
    check('a link that ended comes back by itself', until(lambda: s.connected() and s.told > told + 1, 20) is not None, s.state)
    s.process.terminate()
    s.process.wait(10)
    check('nothing is left after the service', nothing_left(), firewall_and_routes())


def life():
    settings(enabled=False)
    s = Service()
    check('switched off', until(lambda: s.says('Internet link off'), 5) is not None, s.state)
    time.sleep(1)
    before = calls()
    check('switched off, the service sleeps', (n := s.wakeups(8)) == 0 and calls() == before, '%d wake-ups in 8 s' % n)

    settings(aa=True)
    tell(b'l')
    check('switched on, it waits for Android Auto', until(lambda: s.says('Waiting for Android Auto'), 10) is not None, s.state)
    time.sleep(1)
    before = calls()
    check('waiting, it sleeps', (n := s.wakeups(8)) == 0 and calls() == before, '%d wake-ups in 8 s' % n)
    phone('call')
    check('a phone without Android Auto is refused', until(s.connected, 1.5) is None)
    aa = android_auto()
    time.sleep(0.5)
    tell(b'l')
    took = until(s.connected, 10)
    check('Android Auto starts: the link comes up', took is not None, '%s s' % took)
    tell(b'e')
    took = until(lambda: s.says('Link ended') or s.says('Waiting for Android Auto'), 10)
    check('Android Auto ends: so does the link', took is not None, '%s s' % took)
    check('and it waits again', until(lambda: s.says('Waiting for Android Auto'), 10) is not None, s.state)
    phone('call')
    check('a phone that calls then is refused', until(s.connected, 1.5) is None)

    tell(b'l')
    check('Android Auto again: the link too', until(s.connected, 10) is not None)
    wifi(False)
    took = until(lambda: s.says("Waiting for the car's Wi-Fi"), 10)
    check("the car's Wi-Fi goes: the link ends", took is not None, '%s s' % took)
    wifi(True)
    check('it comes back: the service listens again', until(lambda: 'listening' in open(LOG).read().split('Wi-Fi went off')[-1], 10) is not None)
    phone('call')
    check('and the phone can call', until(s.connected, 10) is not None, s.state)

    told = s.told
    phone('call')
    check('a phone that lost its link and calls again gets a new one at once', until(lambda: s.told > told + 1 and s.connected(), 10)
          is not None and 'the phone called again' in open(LOG).read(), s.state)

    settings(enabled=False)
    tell(b'l')
    check('switched off during a link', until(lambda: s.says('Internet link off'), 10) is not None, s.state)
    check('nothing is left', until(nothing_left, 5) is not None, firewall_and_routes())

    settings(aa=True)
    tell(b'l')
    check('switched on during Android Auto', until(s.connected, 10) is not None)
    s.process.kill()
    s.process.wait()
    took = until(nothing_left, 15)
    check('the service is killed: the guard takes everything back', took is not None, '%s s' % took)

    before = os.stat(RUNTIME + '/ready').st_mtime_ns
    s = Service()
    check('it starts again and finds the phone', until(s.connected, 15) is not None, s.state)
    check('the app is told of the start', os.stat(RUNTIME + '/ready').st_mtime_ns > before)
    start = time.time()
    s.process.send_signal(signal.SIGTERM)
    s.process.wait(10)
    check('it is stopped: gone and clean', nothing_left() and time.time() - start < 5, '%.1f s' % (time.time() - start))
    aa.kill()


def silence():
    result = {}

    def quiet_car():
        # A car that says nothing after the handshake: the phone sends its heartbeats and then gives up.
        with socket.create_connection((PHONE, 39831)) as s:
            start = time.time()
            s.sendall(b'YAWLAA01')
            data, beats = b'', []
            while piece := s.recv(4096):
                data += piece
                if len(piece) == 20:
                    beats.append(round(time.time() - start, 1))
            result['phone'] = beats, round(time.time() - start, 1)
    quiet = threading.Thread(target=quiet_car)
    quiet.start()

    # As after a power cut during a link: markers of a start of the head unit that is over.
    settings(phone=MUTE)
    for marker in MARKERS:
        with open(RUNTIME + '/' + marker, 'w') as f:
            f.write('range\n' if marker == 'dns-owned' else '1\n')
    with open(RUNTIME + '/boot', 'w') as f:
        f.write('an earlier one\n')
    s = Service([SYSTEM + '/sh', BASE + '/svc/internet.sh'])
    check('after a restart of the head unit the link comes up', until(s.connected, 15) is not None, s.state)
    with open('/tmp/calls.log') as f:
        text = f.read()
    check('without touching what an earlier start left', 'clearifaceforuid' not in text.split('activate')[0].split('setifdns')[0]
          and open(RUNTIME + '/boot').read() == open('/proc/sys/kernel/random/boot_id').read())
    start = time.time()
    took = until(lambda: not s.connected(), 35)
    check('a phone that falls silent is given up after 25 s', took is not None and 23 < time.time() - start < 27, '%s s' % took)
    quiet.join(35)
    beats, end = result.get('phone', ([], 0))
    check('the phone sends a heartbeat every 5 s', len(beats) >= 4 and all(abs(b - 5 * (i + 1)) < 0.5 for i, b in enumerate(beats)), beats)
    check('and gives a silent car up after 25 s', 24 < end < 27, '%s s' % end)
    s.process.terminate()
    s.process.wait(10)
    check('nothing is left', nothing_left(), firewall_and_routes())


set_up()
{'traffic': traffic, 'life': life, 'silence': silence}[SCENE]()
if failed:
    print(open(LOG).read())
sys.exit(1 if failed else 0)
