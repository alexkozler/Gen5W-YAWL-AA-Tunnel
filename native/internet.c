#define _GNU_SOURCE
#include <arpa/inet.h>
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/if.h>
#include <linux/if_tun.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <signal.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define PORT 39831
#define MTU 16384
#define MAX_LOCAL 32
#define MAX_PEERS 12
#define MAX_PACKET 65535
#define PATH_SIZE 512
#define MAGIC "NEMNET01"
#define TUN_NAME "ennaa0"

static volatile sig_atomic_t stopping;
static const char *base;
static const char *prefs;
static char runtime_dir[PATH_SIZE];
static char network_script[PATH_SIZE];
static const unsigned char heartbeat[20] = {0x45, 0, 0, 20, 0, 0, 0, 0, 0, 253};

typedef struct {
    bool enabled, require_aa;
    char manual[INET_ADDRSTRLEN];
    unsigned ports[8];
    size_t nports;
} Config;

typedef struct {
    char name[IFNAMSIZ];
    uint32_t ip, mask;
    bool wifi;
} Local;

typedef struct {
    Local local;
    uint32_t ip;
    unsigned port;
    const char *reason;
} Peer;

static long long now_ms(void) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    return (long long)t.tv_sec * 1000 + t.tv_nsec / 1000000;
}

static void log_line(const char *format, ...) {
    time_t now = time(NULL);
    struct tm tm;
    char stamp[32];
    localtime_r(&now, &tm);
    strftime(stamp, sizeof(stamp), "%Y-%m-%d %H:%M:%S", &tm);
    printf("%s internet: ", stamp);
    va_list args;
    va_start(args, format);
    vprintf(format, args);
    va_end(args);
    puts("");
    fflush(stdout);
}

static const char *ip_text(uint32_t ip, char out[INET_ADDRSTRLEN]) {
    struct in_addr address = {.s_addr = htonl(ip)};
    return inet_ntop(AF_INET, &address, out, INET_ADDRSTRLEN) ? out : "?";
}

static void state(const char *title, const char *detail, const Peer *peer, bool connected,
                  uint64_t tx, uint64_t rx) {
    char file[PATH_SIZE], temp[PATH_SIZE], local[INET_ADDRSTRLEN] = "", phone[INET_ADDRSTRLEN] = "";
    snprintf(file, sizeof(file), "%s/status.txt", runtime_dir);
    snprintf(temp, sizeof(temp), "%s/status.%ld.tmp", runtime_dir, (long)getpid());
    FILE *f = fopen(temp, "w");
    if (!f) return;
    if (peer) { ip_text(peer->local.ip, local); if (peer->ip) ip_text(peer->ip, phone); }
    fprintf(f, "status=%s\ndetail=%s\nlocal=%s\nphone=%s\ninterface=%s\nconnected=%d\nsent=%llu\nreceived=%llu\n",
            title, detail, local, phone, peer ? peer->local.name : "", connected ? 1 : 0,
            (unsigned long long)tx, (unsigned long long)rx);
    // Newer static bionic implements rename with renameat2, which the Gen5W kernel lacks.
    if (fclose(f) == 0) {
        if (syscall(SYS_renameat, AT_FDCWD, temp, AT_FDCWD, file) != 0) {
            log_line("state rename failed: %s", strerror(errno));
            unlink(temp);
        }
    } else unlink(temp);
}

static void pause_ms(int ms) {
    struct timespec delay = {ms / 1000, (ms % 1000) * 1000000L};
    nanosleep(&delay, NULL);
}

static void signal_stop(int sig) { (void)sig; stopping = 1; }

static void parse_ports(Config *c, const char *text) {
    unsigned ports[8];
    size_t count = 0;
    while (*text && count < 8) {
        while (*text == ',' || isspace((unsigned char)*text)) text++;
        if (!*text || *text == '<') break;
        char *end;
        long port = strtol(text, &end, 10);
        if (end == text || port < 1 || port > 65535) return;
        ports[count++] = (unsigned)port;
        text = end;
    }
    if (count) { memcpy(c->ports, ports, count * sizeof(ports[0])); c->nports = count; }
}

static Config read_config(void) {
    Config c = {.require_aa = true, .ports = {40515, 5277}, .nports = 2};
    FILE *file = fopen(prefs, "r");
    if (!file) return c;
    char line[512];
    while (fgets(line, sizeof(line), file)) {
        if (strstr(line, "name=\"enabled\" value=\"true\"")) c.enabled = true;
        if (strstr(line, "name=\"require_aa\" value=\"false\"")) c.require_aa = false;
        char *start = strstr(line, "name=\"phone_ip\">");
        if (start) {
            start += strlen("name=\"phone_ip\">");
            char *end = strchr(start, '<');
            if (end && end - start < (int)sizeof(c.manual)) {
                char value[INET_ADDRSTRLEN];
                memcpy(value, start, end - start); value[end - start] = 0;
                struct in_addr a;
                if (inet_pton(AF_INET, value, &a) == 1) strcpy(c.manual, value);
            }
        }
        start = strstr(line, "name=\"projection_ports\">");
        if (start) parse_ports(&c, start + strlen("name=\"projection_ports\">"));
    }
    fclose(file);
    return c;
}

static bool wifi_name(const char *name) {
    if (!strncmp(name, "wlan", 4) || !strncmp(name, "swlan", 5) || !strncmp(name, "ap", 2)
            || !strncmp(name, "wifi", 4) || !strncmp(name, "p2p", 3) || !strncmp(name, "softap", 6)) return true;
    char path[128];
    snprintf(path, sizeof(path), "/sys/class/net/%s/wireless", name);
    return access(path, F_OK) == 0;
}

static size_t locals(Local out[MAX_LOCAL]) {
    int fd = socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return 0;
    struct ifreq reqs[MAX_LOCAL];
    struct ifconf conf = {.ifc_len = sizeof(reqs), .ifc_buf = (char *)reqs};
    size_t count = 0;
    if (ioctl(fd, SIOCGIFCONF, &conf) == 0) {
        for (size_t i = 0; i < (size_t)conf.ifc_len / sizeof(reqs[0]) && count < MAX_LOCAL; i++) {
            struct ifreq *r = &reqs[i], flags = *r, mask = *r;
            if (r->ifr_addr.sa_family != AF_INET || !strcmp(r->ifr_name, TUN_NAME) || !strncmp(r->ifr_name, "nemnet", 6)) continue;
            if (ioctl(fd, SIOCGIFFLAGS, &flags) || !(flags.ifr_flags & IFF_UP) || (flags.ifr_flags & IFF_LOOPBACK)) continue;
            if (ioctl(fd, SIOCGIFNETMASK, &mask)) continue;
            Local *local = &out[count++];
            memset(local, 0, sizeof(*local));
            strncpy(local->name, r->ifr_name, IFNAMSIZ - 1);
            local->ip = ntohl(((struct sockaddr_in *)&r->ifr_addr)->sin_addr.s_addr);
            local->mask = ntohl(((struct sockaddr_in *)&mask.ifr_netmask)->sin_addr.s_addr);
            local->wifi = wifi_name(local->name);
        }
    }
    close(fd);
    return count;
}

static bool on_link(const Local *local, uint32_t ip) {
    return local->mask && local->ip != ip && ip != 0 && (local->ip & local->mask) == (ip & local->mask);
}

static bool decode_address(const char *token, uint32_t *address, unsigned *port) {
    const char *colon = strrchr(token, ':');
    if (!colon || sscanf(colon + 1, "%x", port) != 1) return false;
    size_t size = (size_t)(colon - token);
    if (size == 32 && !strncasecmp(token, "0000000000000000FFFF0000", 24)) { token += 24; size = 8; }
    if (size != 8) return false;
    char hex[9]; memcpy(hex, token, 8); hex[8] = 0;
    char *end; unsigned long raw = strtoul(hex, &end, 16);
    if (*end) return false;
    *address = ntohl((uint32_t)raw);
    return true;
}

/* /proc/net/tcp6 represents each 32-bit word in host byte order. Match its
 * native IPv6 local address against /proc/net/if_inet6 to identify the AP. */
static bool ipv6_interface(const char *token, unsigned *port, char iface[IFNAMSIZ]) {
    const char *colon = strrchr(token, ':');
    if (!colon || colon - token != 32 || sscanf(colon + 1, "%x", port) != 1) return false;
    char canonical[33];
    for (int i = 0; i < 4; i++) {
        char word[9]; memcpy(word, token + i * 8, 8); word[8] = 0;
        char *end; unsigned long n = strtoul(word, &end, 16);
        if (*end) return false;
        snprintf(canonical + i * 8, 9, "%08x", ntohl((uint32_t)n));
    }
    FILE *file = fopen("/proc/net/if_inet6", "r");
    if (!file) return false;
    char line[192], address[33], name[IFNAMSIZ]; bool found = false;
    while (fgets(line, sizeof(line), file)) {
        if (sscanf(line, "%32s %*s %*s %*s %*s %15s", address, name) != 2) continue;
        if (!strcasecmp(canonical, address)) { strcpy(iface, name); found = true; break; }
    }
    fclose(file); return found;
}

static bool projection_port(const Config *c, unsigned local, unsigned remote) {
    if (local == PORT || remote == PORT) return false;
    for (size_t i = 0; i < c->nports; i++) if (c->ports[i] == local || c->ports[i] == remote) return true;
    return false;
}

static size_t gpm_inodes(unsigned long *out, size_t capacity) {
    DIR *proc = opendir("/proc");
    if (!proc) return 0;
    struct dirent *entry;
    size_t count = 0;
    while ((entry = readdir(proc)) && count < capacity) {
        if (!isdigit((unsigned char)entry->d_name[0]) || strspn(entry->d_name, "0123456789") != strlen(entry->d_name)) continue;
        char path[128], name[128] = {0};
        snprintf(path, sizeof(path), "/proc/%s/cmdline", entry->d_name);
        FILE *file = fopen(path, "r");
        if (!file) continue;
        fread(name, 1, sizeof(name) - 1, file); fclose(file);
        if (strncmp(name, "com.google.android.projection.sink", strlen("com.google.android.projection.sink"))) continue;
        snprintf(path, sizeof(path), "/proc/%s/fd", entry->d_name);
        DIR *fds = opendir(path);
        if (!fds) continue;
        struct dirent *fd;
        while ((fd = readdir(fds)) && count < capacity) {
            char link[192], target[80];
            snprintf(link, sizeof(link), "%s/%s", path, fd->d_name);
            ssize_t size = readlink(link, target, sizeof(target) - 1);
            if (size < 1) continue;
            target[size] = 0;
            unsigned long inode;
            if (sscanf(target, "socket:[%lu]", &inode) == 1) out[count++] = inode;
        }
        closedir(fds);
    }
    closedir(proc);
    return count;
}

static void add_peer(Peer peers[MAX_PEERS], size_t *count, const Local *local, uint32_t ip,
                     unsigned port, const char *reason, const Config *config) {
    if (ip && !on_link(local, ip)) return;
    if (config->manual[0]) {
        struct in_addr manual;
        if (inet_pton(AF_INET, config->manual, &manual) != 1) return;
        if (!ip) ip = ntohl(manual.s_addr);
        else if (ntohl(manual.s_addr) != ip) return;
    }
    for (size_t i = 0; i < *count; i++) if (peers[i].local.ip == local->ip && peers[i].ip == ip) return;
    if (*count < MAX_PEERS) peers[(*count)++] = (Peer){*local, ip, port, reason};
}

static void arp_peers(Peer peers[MAX_PEERS], size_t *count, const Local *local, unsigned port,
                      const char *reason, const Config *config) {
    FILE *file = fopen("/proc/net/arp", "r");
    if (!file) return;
    char line[256], address[32], iface[IFNAMSIZ]; unsigned flags;
    while (fgets(line, sizeof(line), file)) {
        if (sscanf(line, "%31s %*s %x %*s %*s %15s", address, &flags, iface) != 3 || !(flags & 2) || strcmp(local->name, iface)) continue;
        struct in_addr a;
        if (inet_pton(AF_INET, address, &a) == 1 && on_link(local, ntohl(a.s_addr)))
            add_peer(peers, count, local, ntohl(a.s_addr), port, reason, config);
    }
    fclose(file);
}

static size_t discover(const Config *config, Peer peers[MAX_PEERS], char *detail, size_t detail_size) {
    Local list[MAX_LOCAL];
    size_t nlocal = locals(list), count = 0;
    unsigned long gpm[256];
    size_t ngpm = gpm_inodes(gpm, 256);
    size_t wifi_count = 0;
    char wifi[160] = "", observed[240] = "";
    for (size_t i = 0; i < nlocal; i++) if (list[i].wifi) {
        char ip[INET_ADDRSTRLEN];
        size_t used = strlen(wifi);
        snprintf(wifi + used, sizeof(wifi) - used, "%s%s %s", used ? ", " : "", list[i].name, ip_text(list[i].ip, ip));
        wifi_count++;
    }
    const char *tables[] = {"/proc/net/tcp", "/proc/net/tcp6"};
    int read_tables = 0;
    for (size_t t = 0; t < 2; t++) {
        FILE *file = fopen(tables[t], "r");
        if (!file) continue;
        read_tables++;
        char line[768];
        while (fgets(line, sizeof(line), file)) {
            char local_token[80], remote_token[80]; unsigned socket_state; unsigned long inode = 0;
            int fields = sscanf(line, "%*s %79s %79s %x %*s %*s %*s %*u %*u %lu", local_token, remote_token, &socket_state, &inode);
            if (fields < 3 || socket_state != 1) continue;
            uint32_t local_ip, peer_ip; unsigned local_port, remote_port;
            bool owner = false;
            for (size_t g = 0; g < ngpm; g++) if (gpm[g] == inode) owner = true;
            if (!decode_address(local_token, &local_ip, &local_port) || !decode_address(remote_token, &peer_ip, &remote_port)) {
                char iface[IFNAMSIZ];
                const char *remote_colon = strrchr(remote_token, ':');
                if (remote_colon && sscanf(remote_colon + 1, "%x", &remote_port) == 1
                        && ipv6_interface(local_token, &local_port, iface) && (projection_port(config, local_port, remote_port) || owner)) {
                    for (size_t i = 0; i < nlocal; i++) if (list[i].wifi && !strcmp(list[i].name, iface)) {
                        size_t used = strlen(observed);
                        snprintf(observed + used, sizeof(observed) - used, "%sIPv6 AA on %s:%u/%u", used ? ", " : "", iface, local_port, remote_port);
                        arp_peers(peers, &count, &list[i], local_port, "IPv6 projection/ARP", config);
                        // A phone using IPv6 projection may not have populated the IPv4 ARP cache yet.
                        // Listen on its verified AA access point, then learn the phone's IPv4 source.
                        if (list[i].mask) add_peer(peers, &count, &list[i], 0, local_port, "IPv6 projection/listen", config);
                    }
                }
                continue;
            }
            if (local_port == PORT || remote_port == PORT) continue;
            for (size_t i = 0; i < nlocal; i++) {
                Local *local = &list[i];
                if (local->ip != local_ip || (!local->wifi && config->require_aa)) continue;
                char ip[INET_ADDRSTRLEN]; size_t used = strlen(observed);
                snprintf(observed + used, sizeof(observed) - used, "%s%s:%u/%u", used ? ", " : "", ip_text(peer_ip, ip), local_port, remote_port);
                if (projection_port(config, local_port, remote_port) || owner || !config->require_aa) {
                    add_peer(peers, &count, local, peer_ip, local_port, owner ? "GPM socket" : "projection TCP", config);
                }
            }
        }
        fclose(file);
    }
    if (!config->require_aa && config->manual[0]) {
        struct in_addr a;
        inet_pton(AF_INET, config->manual, &a);
        for (size_t i = 0; i < nlocal; i++) add_peer(peers, &count, &list[i], ntohl(a.s_addr), 0, "manual test", config);
    }
    if (!config->require_aa && !count && !config->manual[0]) {
        for (size_t i = 0; i < nlocal; i++) if (list[i].wifi) arp_peers(peers, &count, &list[i], 0, "ARP peer", config);
    }
    snprintf(detail, detail_size, "Wi-Fi: %s; TCP: %s; tables=%d, GPM sockets=%zu",
             wifi_count ? wifi : "none", observed[0] ? observed : "none", read_tables, ngpm);
    return count;
}

static bool peer_active(const Config *c, const Peer *peer) {
    if (!c->enabled) return false;
    Peer current[MAX_PEERS]; char detail[512];
    size_t n = discover(c, current, detail, sizeof(detail));
    for (size_t i = 0; i < n; i++) if (current[i].local.ip == peer->local.ip && (!current[i].ip || !peer->ip || current[i].ip == peer->ip)) return true;
    return false;
}

static int network(const char *action, const char **extra, size_t count) {
    char *argv[MAX_LOCAL + 12];
    argv[0] = "/system/bin/sh"; argv[1] = network_script; argv[2] = (char *)base; argv[3] = (char *)action;
    if (count > MAX_LOCAL + 6) return -1;
    for (size_t i = 0; i < count; i++) argv[4 + i] = (char *)extra[i];
    argv[4 + count] = NULL;
    pid_t pid = fork();
    if (pid < 0) return -1;
    if (pid == 0) { execv(argv[0], argv); _exit(127); }
    int result;
    while (waitpid(pid, &result, 0) < 0) if (errno != EINTR) return -1;
    return WIFEXITED(result) ? WEXITSTATUS(result) : -1;
}

static bool firewall(const Peer *peer) {
    char local[INET_ADDRSTRLEN], phone[INET_ADDRSTRLEN], target[32];
    if (peer->ip) snprintf(target, sizeof(target), "%s/32", ip_text(peer->ip, phone));
    else {
        unsigned bits = 0; uint32_t mask = peer->local.mask;
        while (mask & 0x80000000U) { bits++; mask <<= 1; }
        if (!bits || mask) return false;
        snprintf(target, sizeof(target), "%s/%u", ip_text(peer->local.ip & peer->local.mask, phone), bits);
    }
    const char *args[] = {peer->local.name, ip_text(peer->local.ip, local), target};
    if (network("firewall", args, 3)) {
        log_line("scoped firewall setup failed");
        return false;
    }
    return true;
}

static int interface_socket(const Local *local) {
    int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    // The factory TCP ADB option assigns eth0 192.168.0.123, overlapping the AA AP.
    // Bind both directions to the observed projection interface as well as its address.
    if (setsockopt(fd, SOL_SOCKET, SO_BINDTODEVICE, local->name, strlen(local->name) + 1)) {
        int saved = errno;
        log_line("bind socket to interface %s failed: %s", local->name, strerror(saved));
        close(fd); errno = saved; return -1;
    }
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    return fd;
}

static int bound_socket(const Local *local) {
    int fd = interface_socket(local);
    if (fd < 0) return -1;
    int one = 1;
    setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
    struct sockaddr_in addr = {.sin_family = AF_INET, .sin_addr.s_addr = htonl(local->ip)};
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr))) { int saved = errno; close(fd); errno = saved; return -1; }
    fcntl(fd, F_SETFL, O_NONBLOCK);
    return fd;
}

static int listener_socket(const Local *local) {
    int fd = interface_socket(local);
    if (fd < 0) return -1;
    struct sockaddr_in addr = {.sin_family = AF_INET, .sin_port = htons(PORT), .sin_addr.s_addr = htonl(local->ip)};
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) || listen(fd, 4)) {
        int saved = errno; close(fd); errno = saved; return -1;
    }
    fcntl(fd, F_SETFL, O_NONBLOCK);
    return fd;
}

static int wait_fd(int fd, short events, int timeout) {
    struct pollfd p = {.fd = fd, .events = events};
    int result;
    do { result = poll(&p, 1, timeout); } while (result < 0 && errno == EINTR && !stopping);
    if (result == 0) errno = ETIMEDOUT;
    if (result > 0 && !(p.revents & events)) { errno = ECONNRESET; return -1; }
    return result > 0 ? 0 : -1;
}

static int connect_phone(const Peer *peer) {
    int fd = bound_socket(&peer->local);
    if (fd < 0) return -1;
    struct sockaddr_in dest = {.sin_family = AF_INET, .sin_port = htons(PORT), .sin_addr.s_addr = htonl(peer->ip)};
    if (connect(fd, (struct sockaddr *)&dest, sizeof(dest))) {
        if (errno != EINPROGRESS || wait_fd(fd, POLLOUT, 1500)) goto failed;
        int error = 0; socklen_t len = sizeof(error);
        if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &len) || error) { if (error) errno = error; goto failed; }
    }
    return fd;
failed: { int saved = errno; close(fd); errno = saved; return -1; }
}

static int exact_io(int fd, void *buffer, size_t length, bool send_data) {
    unsigned char *bytes = buffer;
    long long deadline = now_ms() + 5000;
    while (length && !stopping) {
        int remaining = (int)(deadline - now_ms());
        if (remaining <= 0) { errno = ETIMEDOUT; return -1; }
        if (wait_fd(fd, send_data ? POLLOUT : POLLIN, remaining)) return -1;
        ssize_t n = send_data ? send(fd, bytes, length, MSG_NOSIGNAL) : recv(fd, bytes, length, 0);
        if (n > 0) { bytes += n; length -= (size_t)n; continue; }
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) continue;
        if (!n) errno = ECONNRESET;
        return -1;
    }
    return length ? -1 : 0;
}

static bool handshake(int fd) {
    char hello[] = MAGIC, response[8]; unsigned char id[4];
    if (exact_io(fd, hello, 8, true) || exact_io(fd, response, 8, false)) return false;
    if (memcmp(response, MAGIC, 8)) { errno = EPROTO; return false; }
    if (exact_io(fd, id, 4, false)) return false;
    return true;
}

static int transport(Peer *peer) {
    char local[INET_ADDRSTRLEN], phone[INET_ADDRSTRLEN], detail[160];
    ip_text(peer->local.ip, local); if (peer->ip) ip_text(peer->ip, phone); else strcpy(phone, "auto-discovery");
    log_line("candidate %s on %s (%s), %s port=%u", phone, peer->local.name, local, peer->reason, peer->port);
    if (peer->ip) {
        const char *args[] = {peer->local.name, local, phone};
        network("peer-route", args, 3);
    }
    if (!firewall(peer)) {
        state("Firewall setup failed", "Could not install the scoped relay rules. Retrying.", peer, false, 0, 0);
        return -1;
    }
    int listener = listener_socket(&peer->local);
    if (listener < 0) log_line("listen %s:%d failed: %s", local, PORT, strerror(errno));
    else log_line("listening on %s:%d bound to %s for phone-initiated connection", local, PORT, peer->local.name);

    long long end = now_ms() + 12000, next_outbound = 0, next_check = 0;
    int relay = -1;
    while (!stopping && now_ms() < end) {
        if (now_ms() >= next_check) {
            Config current = read_config();
            if (!peer_active(&current, peer)) break;
            next_check = now_ms() + 1500;
        }
        if (listener >= 0) {
            struct sockaddr_in remote; socklen_t size = sizeof(remote);
            int fd = accept(listener, (struct sockaddr *)&remote, &size);
            if (fd >= 0) {
                fcntl(fd, F_SETFD, FD_CLOEXEC); fcntl(fd, F_SETFL, O_NONBLOCK);
                int one = 1; setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
                uint32_t remote_ip = ntohl(remote.sin_addr.s_addr);
                if ((peer->ip && remote_ip == peer->ip) || (!peer->ip && on_link(&peer->local, remote_ip))) {
                    char actual[INET_ADDRSTRLEN]; log_line("phone initiated TCP connection from %s", ip_text(remote_ip, actual));
                    if (handshake(fd)) {
                        if (!peer->ip) {
                            peer->ip = remote_ip;
                            if (network("cleanup", NULL, 0) || !firewall(peer)) { close(fd); break; }
                        }
                        relay = fd; break;
                    }
                    log_line("incoming relay handshake failed: %s", strerror(errno));
                } else { log_line("ignored TCP connection from a different peer"); }
                close(fd);
            }
        }
        if (peer->ip && now_ms() >= next_outbound) {
            int fd = connect_phone(peer);
            if (fd >= 0) {
                log_line("HU initiated TCP connection to %s:%d", phone, PORT);
                if (handshake(fd)) { relay = fd; break; }
                log_line("outgoing relay handshake failed: %s", strerror(errno)); close(fd);
                snprintf(detail, sizeof(detail), "TCP connected to %s but the relay handshake failed.", phone);
            } else {
                int error = errno;
                log_line("connect %s:%d: %s", phone, PORT, strerror(error));
                snprintf(detail, sizeof(detail), "Phone %s: %s. Waiting for relay.", phone, strerror(error));
            }
            state("Waiting for phone relay", detail, peer, false, 0, 0);
            next_outbound = now_ms() + 3000;
        }
        pause_ms(200);
    }
    if (listener >= 0) close(listener);
    return relay;
}

static int create_tun(void) {
    if (access("/sys/class/net/" TUN_NAME, F_OK) == 0) { errno = EEXIST; return -1; }
    int fd = open("/dev/tun", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) fd = open("/dev/net/tun", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -1;
    struct ifreq ifr;
    memset(&ifr, 0, sizeof(ifr)); ifr.ifr_flags = IFF_TUN | IFF_NO_PI;
    strcpy(ifr.ifr_name, TUN_NAME);
    if (ioctl(fd, TUNSETIFF, &ifr) || strcmp(ifr.ifr_name, TUN_NAME)) { int saved = errno; close(fd); errno = saved; return -1; }
    return fd;
}

static int activate(const Peer *peer) {
    Local list[MAX_LOCAL]; size_t n = locals(list);
    char local[INET_ADDRSTRLEN], phone[INET_ADDRSTRLEN];
    char cidrs[MAX_LOCAL][32]; const char *args[MAX_LOCAL + 3] = {peer->local.name,
        ip_text(peer->local.ip, local), ip_text(peer->ip, phone)};
    size_t count = 3;
    for (size_t i = 0; i < n; i++) {
        unsigned bits = 0; uint32_t mask = list[i].mask;
        while (mask & 0x80000000U) { bits++; mask <<= 1; }
        if (!bits || mask) continue;
        char ip[INET_ADDRSTRLEN];
        snprintf(cidrs[count - 3], sizeof(cidrs[0]), "%s/%u", ip_text(list[i].ip & list[i].mask, ip), bits);
        args[count] = cidrs[count - 3]; count++;
    }
    return network("activate", args, count);
}

static int packet_length(const unsigned char *p, size_t available) {
    if (available < 20) return 0;
    int len = (p[2] << 8) | p[3], ihl = (p[0] & 15) * 4;
    if ((p[0] >> 4) != 4 || ihl < 20 || len < ihl) return -1;
    return len;
}

static bool forwarded(const unsigned char *p, size_t available, bool from_phone) {
    static const unsigned char tunnel_ip[4] = {198, 18, 0, 1};
    int len = packet_length(p, available);
    if (len < 20 || (size_t)len != available || (p[9] != 6 && p[9] != 17) || (p[6] & 0x3f) || p[7]) return false;
    // The stock AP enables IP forwarding. Only accept replies addressed to this TUN,
    // and only relay requests sourced from it, to keep stock vehicle interfaces isolated.
    return !memcmp(p + (from_phone ? 16 : 12), tunnel_ip, sizeof(tunnel_ip));
}

static int monitor_routes(void) {
    int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC | SOCK_NONBLOCK, NETLINK_ROUTE);
    if (fd < 0) return -1;
    struct sockaddr_nl addr = {.nl_family = AF_NETLINK,
            .nl_groups = RTMGRP_IPV4_ROUTE | RTMGRP_IPV4_RULE | RTMGRP_IPV4_IFADDR};
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr))) { close(fd); return -1; }
    return fd;
}

static void forward_packets(int relay, int tun, const Peer *peer) {
    unsigned char inbound[MAX_PACKET * 2], outbound[MAX_PACKET];
    size_t received = 0, out_size = 0, out_offset = 0;
    uint64_t tx = 0, rx = 0;
    long long last_receive = now_ms(), last_heartbeat = last_receive, last_check = 0, last_report = 0, last_log = 0;
    long long last_firewall = last_receive, last_registration = last_receive;
    int route_events = monitor_routes();
    int registration = network("register", NULL, 0);
    bool route_changed = false;
    int missing = 0;
    const char *end_reason = "stopped";
    bool out_is_packet = false;
    while (!stopping) {
        if (registration == 1) { end_reason = "virtual default cleanup failed"; break; }
        long long now = now_ms();
        if ((route_changed && now - last_registration >= 1000) || now - last_registration >= (registration == 0 ? 20000 : 60000)) {
            registration = network("register", NULL, 0);
            last_registration = now_ms(); route_changed = false;
            if (registration == 1) { end_reason = "virtual default cleanup failed"; break; }
        }
        if (now - last_check >= 2000) {
            last_check = now;
            Config current = read_config();
            if (!current.enabled) { end_reason = "disabled from HU app"; break; }
            missing = peer_active(&current, peer) ? 0 : missing + 1;
            if (missing >= 2) { end_reason = "projection peer disappeared"; break; }
        }
        if (now - last_firewall >= 30000) {
            // Android or another projection package may refresh the stock firewall.
            // Reapply only this service's uniquely named, scoped rules.
            if (!firewall(peer)) { end_reason = "scoped firewall refresh failed"; break; }
            last_firewall = now_ms();
        }
        if (now - last_receive >= 25000) { end_reason = "phone heartbeat timed out"; break; }
        if (!out_size && now - last_heartbeat >= 5000) {
            memcpy(outbound, heartbeat, sizeof(heartbeat)); out_size = sizeof(heartbeat); out_offset = 0;
            out_is_packet = false; last_heartbeat = now;
        }
        int size = packet_length(inbound, received);
        if (size < 0) { end_reason = "invalid relay packet framing"; break; }
        while (size > 0 && received >= (size_t)size) {
            if (forwarded(inbound, size, true)) {
                ssize_t n = write(tun, inbound, size);
                if (n < 0 && (errno == EAGAIN || errno == EINTR)) break;
                if (n != size) { end_reason = "TUN downlink write failed"; goto finished; }
                rx += (uint64_t)n;
            }
            received -= (size_t)size; memmove(inbound, inbound + size, received);
            size = packet_length(inbound, received);
            if (size < 0) { end_reason = "invalid relay packet framing"; goto finished; }
        }
        if (now - last_report >= 1000) {
            state("Phone link active", registration == 0
                    ? "Public IPv4 via the phone. Virtual default route available to NEMESIS Manager."
                    : "Public IPv4 via the phone. Manager default route unavailable.", peer, true, tx, rx);
            last_report = now;
        }
        if (now - last_log >= 60000) { log_line("traffic sent=%llu received=%llu", (unsigned long long)tx, (unsigned long long)rx); last_log = now; }
        struct pollfd endpoints[3] = {{relay, 0, 0}, {tun, 0, 0}, {route_events, POLLIN, 0}};
        if (received < sizeof(inbound)) endpoints[0].events |= POLLIN;
        if (out_size) endpoints[0].events |= POLLOUT;
        if (!out_size) endpoints[1].events |= POLLIN;
        if (size > 0 && received >= (size_t)size) endpoints[1].events |= POLLOUT;
        int ready = poll(endpoints, 3, 250);
        if (ready < 0) { if (errno == EINTR) continue; end_reason = "poll error"; break; }
        if (endpoints[2].revents & (POLLIN | POLLERR)) {
            unsigned char events[4096];
            while (recv(route_events, events, sizeof(events), MSG_DONTWAIT) > 0) {}
            route_changed = true;
        }
        if (endpoints[0].revents & POLLIN) {
            ssize_t n = recv(relay, inbound + received, sizeof(inbound) - received, 0);
            if (n > 0) { received += (size_t)n; last_receive = now_ms(); }
            else if (n == 0 || (errno != EAGAIN && errno != EINTR)) { end_reason = "phone connection closed"; break; }
        }
        if ((endpoints[0].revents & POLLOUT) && out_size) {
            ssize_t n = send(relay, outbound + out_offset, out_size - out_offset, MSG_NOSIGNAL);
            if (n > 0) {
                out_offset += (size_t)n;
                if (out_offset == out_size) { if (out_is_packet) tx += out_size; out_offset = out_size = 0; }
            } else if (n == 0 || (errno != EAGAIN && errno != EINTR)) { end_reason = "phone connection write failed"; break; }
        }
        if ((endpoints[1].revents & POLLIN) && !out_size) {
            ssize_t n = read(tun, outbound, sizeof(outbound));
            if (n > 0 && forwarded(outbound, (size_t)n, false)) { out_size = (size_t)n; out_is_packet = true; out_offset = 0; }
            else if (n == 0 || (n < 0 && errno != EAGAIN && errno != EINTR)) { end_reason = "TUN uplink closed"; break; }
        }
        if (endpoints[0].revents & (POLLERR | POLLHUP | POLLNVAL)) { end_reason = "phone socket disconnected"; break; }
        if (endpoints[1].revents & (POLLERR | POLLHUP | POLLNVAL)) { end_reason = "TUN interface disconnected"; break; }
    }
finished:
    if (route_events >= 0) close(route_events);
    log_line("tunnel ended: %s; sent=%llu received=%llu", end_reason, (unsigned long long)tx, (unsigned long long)rx);
    state("Link disconnected", end_reason, peer, false, tx, rx);
}

static int run_daemon(void) {
    log_line("root service started uid=%d", getuid());
    bool clean = network("cleanup", NULL, 0) == 0;
    char last_detail[512] = "";
    long long last_notice = 0;
    bool preceding_enabled = false;
    while (!stopping) {
        if (!clean) {
            clean = network("cleanup", NULL, 0) == 0;
            if (!clean) {
                state("Recovering network state", "Retrying removal of the previous tunnel rules.", NULL, false, 0, 0);
                pause_ms(3000); continue;
            }
        }
        Config config = read_config();
        if (!config.enabled) {
            if (preceding_enabled || !last_notice) log_line("disabled; waiting for GUI enable");
            state("Internet link off", "Enable link in the head unit app.", NULL, false, 0, 0);
            preceding_enabled = false; last_notice = now_ms();
            pause_ms(1000); continue;
        }
        if (!preceding_enabled) { log_line("enabled; AA-only=%d, manual=%s", config.require_aa, config.manual[0] ? config.manual : "auto"); preceding_enabled = true; }
        Peer peers[MAX_PEERS]; char detail[512];
        size_t count = discover(&config, peers, detail, sizeof(detail));
        if (strcmp(detail, last_detail) || now_ms() - last_notice >= 30000) {
            log_line("discovery: %s; candidates=%zu", detail, count);
            strcpy(last_detail, detail); last_notice = now_ms();
        }
        if (!count) {
            state(config.require_aa ? "Waiting for Android Auto" : "Waiting for Wi-Fi peer", detail, NULL, false, 0, 0);
            pause_ms(1500); continue;
        }
        for (size_t i = 0; i < count && !stopping && read_config().enabled; i++) {
            Peer *peer = &peers[i];
            state("Connecting to phone", "Trying the local Wi-Fi relay in both directions.", peer, false, 0, 0);
            int relay = transport(peer);
            if (relay < 0) {
                clean = network("cleanup", NULL, 0) == 0;
                if (!clean) break;
                continue;
            }
            log_line("relay handshake completed");
            int tun = create_tun();
            if (tun < 0) {
                char message[160]; snprintf(message, sizeof(message), "TUN device: %s", strerror(errno));
                log_line("%s", message); state("TUN unavailable", message, peer, false, 0, 0);
            } else if (activate(peer)) {
                log_line("temporary routing or DNS setup failed; rolling back");
                state("Network setup failed", "Relay reached, but routing or DNS setup failed. Export the report.", peer, false, 0, 0);
            } else if (!stopping && read_config().enabled) {
                log_line("root TUN active (no Android VPN prompt)");
                forward_packets(relay, tun, peer);
            }
            network("routes-down", NULL, 0);
            if (tun >= 0) close(tun);
            close(relay);
            clean = network("cleanup", NULL, 0) == 0;
            if (!clean) break;
            for (int j = 0; j < 10 && !stopping && read_config().enabled; j++) pause_ms(500);
        }
        pause_ms(1000);
    }
    network("cleanup", NULL, 0);
    log_line("root service stopped");
    return 0;
}

int main(int argc, char **argv) {
    if (argc < 3 || (strcmp(argv[1], "--run") && strcmp(argv[1], "--cleanup"))) {
        fprintf(stderr, "usage: %s --run PACKAGE_DIR PREFS_XML | --cleanup PACKAGE_DIR\n", argv[0]); return 2;
    }
    if (getuid() != 0) { fprintf(stderr, "root required\n"); return 1; }
    base = argv[2];
    if (strlen(base) > PATH_SIZE - 80) return 2;
    snprintf(runtime_dir, sizeof(runtime_dir), "%s/runtime", base);
    snprintf(network_script, sizeof(network_script), "%s/scripts/network.sh", base);
    umask(022); mkdir(runtime_dir, 0755);
    char lock_path[PATH_SIZE]; snprintf(lock_path, sizeof(lock_path), "%s/lock", runtime_dir);
    int lock = open(lock_path, O_RDWR | O_CREAT | O_CLOEXEC, 0600);
    if (lock < 0) return 1;
    bool cleanup = !strcmp(argv[1], "--cleanup");
    int attempts = cleanup ? 100 : 5;
    int acquired = -1;
    while (attempts-- > 0 && (acquired = flock(lock, LOCK_EX | LOCK_NB)) != 0) pause_ms(100);
    if (acquired) { log_line("service or recovery cleanup already running"); close(lock); return 1; }
    if (cleanup) { int rc = network("cleanup", NULL, 0); close(lock); return rc; }
    if (argc != 4) { close(lock); return 2; }
    prefs = argv[3];
    signal(SIGTERM, signal_stop); signal(SIGINT, signal_stop); signal(SIGPIPE, SIG_IGN);

    // Keep a recovery child alive until the service and any in-flight network script exit.
    // NEMESIS may SIGKILL the service after a short stop timeout; this child still removes
    // our temporary DNS/policy/filter changes. The inherited flock blocks a competing start.
    int watchdog[2];
    if (pipe(watchdog)) { close(lock); return 1; }
    pid_t guard = fork();
    if (guard < 0) { close(watchdog[0]); close(watchdog[1]); close(lock); return 1; }
    if (guard == 0) {
        close(watchdog[1]);
        // Detach the recovery process from the service's session/terminal so that a killed
        // parent cannot take the guard with it. Its independent log also survives the parent.
        setsid(); signal(SIGHUP, SIG_IGN); signal(SIGTERM, SIG_IGN); signal(SIGINT, SIG_IGN);
        char recovery_log[PATH_SIZE]; snprintf(recovery_log, sizeof(recovery_log), "%s/recovery.log", runtime_dir);
        int logfd = open(recovery_log, O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC, 0644);
        if (logfd >= 0) { dup2(logfd, STDOUT_FILENO); dup2(logfd, STDERR_FILENO); close(logfd); }
        char byte;
        while (read(watchdog[0], &byte, 1) < 0 && errno == EINTR) {}
        close(watchdog[0]);
        log_line("recovery guard: parent exited; cleaning temporary network state");
        int cleanup_rc = network("cleanup", NULL, 0);
        log_line("recovery guard: cleanup rc=%d", cleanup_rc);
        state("Root service stopped", cleanup_rc == 0 ? "Temporary network state has been removed." : "Network cleanup could not be confirmed. Export the recovery log.", NULL, false, 0, 0);
        close(lock); _exit(0);
    }
    close(watchdog[0]);
    int rc = run_daemon();
    close(watchdog[1]);
    int status; while (waitpid(guard, &status, 0) < 0 && errno == EINTR) {}
    close(lock); return rc;
}
