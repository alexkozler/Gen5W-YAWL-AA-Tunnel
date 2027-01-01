/*
 * YAWL AA Tunnel's root service: internet for the head unit over the phone's Android Auto Wi-Fi.
 *
 * It sleeps in one poll() until something happens and only then looks: the app says that Android Auto started or
 * ended or that a setting changed (control socket), a phone connects (listener), or the kernel reports a change of
 * addresses or routes (netlink). The only clock is the link's heartbeat, since nothing says that a phone is gone
 * without a word, or that another package has given DNS back.
 */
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
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#ifndef VERSION
#define VERSION "development"   // build.py sets it
#endif
#define PORT 39831              // network.sh and Protocol.java have it too
#define MTU 16384               // as network.sh sets it
#define MAGIC "YAWLAA01"
#define TUN_NAME "enyawl0"
#define CONTROL "yawl.aa.tunnel" // the app's way in, an abstract socket
#define HEARTBEAT_MS 5000       // as in Protocol.java
#define DEAD_MS 25000
#define ANSWER_MS 5000          // for the phone's part of the handshake: it may have to wake its mobile data
#define LOCK_SECONDS 10         // for an earlier service to clean up; it takes about two
#define TABLE 197               // network.sh's routing tables
#define FALLBACK_TABLE 198
#define SETUP_TRIES 6           // in a row, each after a change in the network
#define DNS_TRIES 6             // for DNS that another package has, one with each heartbeat
#define MAX_LOCAL 32
#define MAX_PEERS 12
#define MAX_CLIENTS 6
#define MAX_PACKET 65535
#define PATH_SIZE 512

static const char *base;
static const char *prefs;
static char runtime_dir[PATH_SIZE];
static char network_script[PATH_SIZE];

typedef struct {
    bool enabled, require_aa;
    uint32_t manual;            // the phone's address from Settings, or 0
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
    uint32_t ip;                // 0: any phone on that Wi-Fi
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

/* ---- What happens: every wait below also wakes for these ---- */

enum { QUIT, ROUTES, CONTROLS, CLIENTS, EVENTS = CLIENTS + MAX_CLIENTS };
/* What the app sends, one letter each. */
enum { WATCH = 'w', LOOK = 'l', ENDED = 'e' };

static volatile sig_atomic_t stopping;
static int quit[2] = {-1, -1};  // readable for good once we are to stop
static int routes = -1, control = -1;
static struct { int fd; bool watching; } clients[MAX_CLIENTS];

static bool look = true;        // Android Auto started or a setting changed: read all again and call the phone
static bool aa_ended;           // the car said that its Android Auto session is over
static bool wifi_changed;       // interfaces or addresses
static bool routes_changed;     // routes or rules
static bool others_changed;     // any of these, and it was not us
static bool held_up;            // another connection goes first or the setup failed: look again once others_changed
static int tun_index;           // the number of our last TUN

static char shown[1024];        // the state as the app reads it: key=value lines, an empty one at the end

static void signal_nothing(int number) { (void)number; } // only ends the system call
static void signal_stop(int sig) {
    (void)sig;
    int saved = errno;
    stopping = 1;
    if (write(quit[1], "", 1) < 0) {}
    errno = saved;
}

static void drop_client(int i) {
    close(clients[i].fd);
    clients[i].fd = -1;
    clients[i].watching = false;
}

static void show_client(int i) {
    size_t length = strlen(shown);
    if (send(clients[i].fd, shown, length, MSG_NOSIGNAL | MSG_DONTWAIT) != (ssize_t)length) drop_client(i);
}

static void state(const char *title, const char *detail, const Peer *peer, bool connected) {
    char text[sizeof(shown)], local[INET_ADDRSTRLEN] = "", phone[INET_ADDRSTRLEN] = "";
    if (peer) { ip_text(peer->local.ip, local); if (peer->ip) ip_text(peer->ip, phone); }
    snprintf(text, sizeof(text) - 2, "status=%s\ndetail=%.700s\nlocal=%s\nphone=%s\ninterface=%s\nconnected=%d",
             title, detail, local, phone, peer ? peer->local.name : "", connected);
    strcat(text, "\n\n");
    if (!strcmp(text, shown)) return;
    strcpy(shown, text);
    log_line("%s: %s", title, detail);
    for (int i = 0; i < MAX_CLIENTS; i++) if (clients[i].watching) show_client(i);
}

static int control_socket(void) {
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    memcpy(addr.sun_path + 1, CONTROL, strlen(CONTROL));
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
    if (fd < 0) return -1;
    if (bind(fd, (struct sockaddr *)&addr, offsetof(struct sockaddr_un, sun_path) + 1 + strlen(CONTROL))
            || listen(fd, 8)) { close(fd); return -1; }
    return fd;
}

static int route_socket(void) {
    int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC | SOCK_NONBLOCK, NETLINK_ROUTE);
    if (fd < 0) return -1;
    struct sockaddr_nl addr = {.nl_family = AF_NETLINK,
            .nl_groups = RTMGRP_LINK | RTMGRP_IPV4_IFADDR | RTMGRP_IPV4_ROUTE | RTMGRP_IPV4_RULE};
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr))) { close(fd); return -1; }
    return fd;
}

static bool events_open(void) {
    for (int i = 0; i < MAX_CLIENTS; i++) clients[i].fd = -1;
    routes = route_socket();
    control = control_socket();
    if (routes < 0 || control < 0) { log_line("cannot listen for events: %s", strerror(errno)); return false; }
    // The app waits for this file when it was open before us.
    char path[PATH_SIZE + 8];
    snprintf(path, sizeof(path), "%s/ready", runtime_dir);
    int fd = open(path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
    if (fd >= 0) close(fd);
    return true;
}

static void events_fill(struct pollfd p[EVENTS]) {
    p[QUIT] = (struct pollfd){quit[0], POLLIN, 0};
    p[ROUTES] = (struct pollfd){routes, POLLIN, 0};
    p[CONTROLS] = (struct pollfd){control, POLLIN, 0};
    for (int i = 0; i < MAX_CLIENTS; i++) p[CLIENTS + i] = (struct pollfd){clients[i].fd, POLLIN, 0};
}

static void hear_client(int i) {
    char said[32];
    ssize_t n = recv(clients[i].fd, said, sizeof(said), MSG_DONTWAIT);
    if (n < 0 && (errno == EAGAIN || errno == EINTR)) return;
    for (ssize_t c = 0; c < n; c++) {
        if (said[c] == WATCH) clients[i].watching = true;
        if (said[c] == LOOK) { look = true; aa_ended = false; }
        if (said[c] == ENDED) aa_ended = true;
    }
    if (n <= 0) drop_client(i);
    else if (clients[i].watching) show_client(i);
}

/* Whether a report is about our TUN, our routing tables or the rules for them. */
static bool about_us(struct nlmsghdr *m) {
    if (m->nlmsg_type < RTM_NEWROUTE) // a report about an address has the interface's number in the same place
        return ((struct ifinfomsg *)NLMSG_DATA(m))->ifi_index == tun_index;
    struct rtmsg *route = NLMSG_DATA(m); // and one about a rule its table
    if (route->rtm_table == TABLE || route->rtm_table == FALLBACK_TABLE) return true;
    if (m->nlmsg_type >= RTM_NEWRULE) return false;
    int left = (int)RTM_PAYLOAD(m), device = 0;
    for (struct rtattr *a = RTM_RTA(route); RTA_OK(a, left); a = RTA_NEXT(a, left))
        if (a->rta_type == RTA_OIF) memcpy(&device, RTA_DATA(a), sizeof(device));
    return device && device == tun_index;
}

static void hear_kernel(void) {
    _Alignas(struct nlmsghdr) char buffer[8192];
    for (;;) {
        ssize_t n = recv(routes, buffer, sizeof(buffer), 0);
        if (n < 0 && errno == ENOBUFS) { wifi_changed = routes_changed = others_changed = true; continue; } // some were lost
        if (n <= 0) return;
        unsigned left = (unsigned)n;
        for (struct nlmsghdr *m = (struct nlmsghdr *)buffer; NLMSG_OK(m, left); m = NLMSG_NEXT(m, left)) {
            if (m->nlmsg_type >= RTM_NEWROUTE) routes_changed = true;
            else wifi_changed = true;
            if (!about_us(m)) others_changed = true;
        }
    }
}

static void events_take(const struct pollfd p[EVENTS]) {
    for (int i = 0; i < MAX_CLIENTS; i++) if (clients[i].fd >= 0 && p[CLIENTS + i].revents) hear_client(i);
    if (p[CONTROLS].revents) {
        int fd = accept4(control, NULL, NULL, SOCK_CLOEXEC | SOCK_NONBLOCK), i = 0;
        while (i < MAX_CLIENTS && clients[i].fd >= 0) i++;
        if (fd >= 0 && i < MAX_CLIENTS) { clients[i].fd = fd; hear_client(i); }
        else if (fd >= 0) close(fd);
    }
    if (p[ROUTES].revents) hear_kernel();
}

/* ---- Settings, as the app's preferences file has them ---- */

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
    // Android keeps the last good file beside it while it writes, and after a power cut meanwhile.
    char backup[PATH_SIZE], line[512];
    snprintf(backup, sizeof(backup), "%s.bak", prefs);
    FILE *file = fopen(backup, "r");
    if (!file) file = fopen(prefs, "r");
    if (!file) return c;
    while (fgets(line, sizeof(line), file)) {
        if (strstr(line, "name=\"enabled\" value=\"true\"")) c.enabled = true;
        if (strstr(line, "name=\"require_aa\" value=\"false\"")) c.require_aa = false;
        char *start = strstr(line, "name=\"phone_ip\">");
        if (start) {
            start += strlen("name=\"phone_ip\">");
            char *end = strchr(start, '<');
            if (end && end - start < INET_ADDRSTRLEN) {
                char value[INET_ADDRSTRLEN];
                memcpy(value, start, end - start); value[end - start] = 0;
                struct in_addr a;
                if (inet_pton(AF_INET, value, &a) == 1) c.manual = ntohl(a.s_addr);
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
            if (r->ifr_addr.sa_family != AF_INET || !strcmp(r->ifr_name, TUN_NAME)) continue;
            if (ioctl(fd, SIOCGIFFLAGS, &flags) || !(flags.ifr_flags & IFF_UP) || (flags.ifr_flags & IFF_LOOPBACK)) continue;
            if (ioctl(fd, SIOCGIFNETMASK, &mask)) continue;
            Local *local = &out[count++];
            memset(local, 0, sizeof(*local));
            memcpy(local->name, r->ifr_name, IFNAMSIZ); // the kernel ends it with a 0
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
        size_t length = fread(name, 1, sizeof(name) - 1, file);
        fclose(file);
        if (!length || strncmp(name, "com.google.android.projection.sink", strlen("com.google.android.projection.sink"))) continue;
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
                     const char *reason, const Config *config) {
    if (config->manual) {
        if (ip && ip != config->manual) return;
        ip = config->manual;
    }
    if (ip && !on_link(local, ip)) return;
    for (size_t i = 0; i < *count; i++) if (peers[i].local.ip == local->ip && peers[i].ip == ip) return;
    if (*count < MAX_PEERS) peers[(*count)++] = (Peer){*local, ip, reason};
}

static void arp_peers(Peer peers[MAX_PEERS], size_t *count, const Local *local, const char *reason,
                      const Config *config) {
    FILE *file = fopen("/proc/net/arp", "r");
    if (!file) return;
    char line[256], address[32], iface[IFNAMSIZ]; unsigned flags;
    while (fgets(line, sizeof(line), file)) {
        if (sscanf(line, "%31s %*s %x %*s %*s %15s", address, &flags, iface) != 3 || !(flags & 2) || strcmp(local->name, iface)) continue;
        struct in_addr a;
        if (inet_pton(AF_INET, address, &a) == 1) add_peer(peers, count, local, ntohl(a.s_addr), reason, config);
    }
    fclose(file);
}

/* The car's Wi-Fi, and for tests also the network of an address set by hand. */
static bool usable(const Config *config, const Local *local) {
    return local->wifi || (!config->require_aa && config->manual && on_link(local, config->manual));
}

static void append(char *text, size_t size, const char *format, ...) {
    size_t used = strlen(text);
    if (used) used += (size_t)snprintf(text + used, size - used, ", ");
    if (used >= size) return;
    va_list args;
    va_start(args, format);
    vsnprintf(text + used, size - used, format, args);
    va_end(args);
}

/* The phones that Android Auto runs with over Wi-Fi now: the far ends of its connections. */
static size_t projection_peers(const Config *config, const Local *list, size_t nlocal, Peer peers[MAX_PEERS],
                               char *seen, size_t seen_size) {
    unsigned long gpm[256];
    size_t ngpm = gpm_inodes(gpm, 256), count = 0;
    const char *tables[] = {"/proc/net/tcp", "/proc/net/tcp6"};
    for (size_t t = 0; t < 2; t++) {
        FILE *file = fopen(tables[t], "r");
        if (!file) continue;
        char line[768];
        while (fgets(line, sizeof(line), file)) {
            char local_token[80], remote_token[80], iface[IFNAMSIZ] = "", ip[INET_ADDRSTRLEN];
            unsigned socket_state, local_port, remote_port; unsigned long inode = 0;
            uint32_t local_ip = 0, peer_ip = 0;
            int fields = sscanf(line, "%*s %79s %79s %x %*s %*s %*s %*u %*u %lu", local_token, remote_token, &socket_state, &inode);
            if (fields < 3 || socket_state != 1) continue;
            bool owner = false;
            for (size_t g = 0; g < ngpm; g++) if (gpm[g] == inode) owner = true;
            bool v4 = decode_address(local_token, &local_ip, &local_port) && decode_address(remote_token, &peer_ip, &remote_port);
            if (!v4) {
                const char *colon = strrchr(remote_token, ':');
                if (!colon || sscanf(colon + 1, "%x", &remote_port) != 1
                        || !ipv6_interface(local_token, &local_port, iface)) continue;
            }
            if (!owner && !projection_port(config, local_port, remote_port)) continue;
            for (size_t i = 0; i < nlocal; i++) {
                const Local *local = &list[i];
                if (!local->wifi || (v4 ? local->ip != local_ip : strcmp(local->name, iface) != 0)) continue;
                if (v4) {
                    append(seen, seen_size, "%s:%u/%u", ip_text(peer_ip, ip), local_port, remote_port);
                    add_peer(peers, &count, local, peer_ip, owner ? "Android Auto's connection" : "projection port", config);
                } else {
                    append(seen, seen_size, "IPv6 on %s:%u/%u", iface, local_port, remote_port);
                    arp_peers(peers, &count, local, "Android Auto over IPv6", config);
                    // Its IPv4 address may not be known yet: then whoever calls on this Wi-Fi.
                    add_peer(peers, &count, local, 0, "Android Auto over IPv6", config);
                }
            }
        }
        fclose(file);
    }
    return count;
}

/* The phones to link with now; detail says what was seen. */
static size_t find_peers(const Config *config, Peer peers[MAX_PEERS], char *detail, size_t detail_size) {
    Local list[MAX_LOCAL];
    size_t nlocal = locals(list), count = 0;
    char wifi[160] = "", seen[240] = "", ip[INET_ADDRSTRLEN];
    for (size_t i = 0; i < nlocal; i++) if (list[i].wifi) append(wifi, sizeof(wifi), "%s %s", list[i].name, ip_text(list[i].ip, ip));
    if (config->require_aa) {
        if (!aa_ended) count = projection_peers(config, list, nlocal, peers, seen, sizeof(seen));
    } else for (size_t i = 0; i < nlocal; i++) if (usable(config, &list[i])) {
        if (config->manual) add_peer(peers, &count, &list[i], 0, "address from Settings", config);
        else arp_peers(peers, &count, &list[i], "phone on the Wi-Fi", config);
    }
    snprintf(detail, detail_size, "Wi-Fi: %s; Android Auto: %s", wifi[0] ? wifi : "none", seen[0] ? seen : "not connected");
    return count;
}

/* ---- The network script. It ends its pipe when it is done, so the packet loop can go on meanwhile ---- */

/* How it ends; the last three can come together. */
enum { DONE = 0, FAILED = 1, NO_MANAGER = 4, SHARED_DNS = 8, NOT_FIRST = 16 };
typedef struct { pid_t pid; int fd; } Job;

static bool job_start(Job *job, const char *action, const char **extra, size_t count) {
    char *argv[MAX_LOCAL + 12];
    int ends[2];
    if (count > MAX_LOCAL + 6 || pipe2(ends, O_CLOEXEC)) return false;
    argv[0] = "/system/bin/sh"; argv[1] = network_script; argv[2] = (char *)base; argv[3] = (char *)action;
    for (size_t i = 0; i < count; i++) argv[4 + i] = (char *)extra[i];
    argv[4 + count] = NULL;
    job->pid = fork();
    if (job->pid == 0) { fcntl(ends[1], F_SETFD, 0); execv(argv[0], argv); _exit(FAILED); }
    close(ends[1]);
    if (job->pid < 0) { close(ends[0]); job->pid = 0; return false; }
    job->fd = ends[0];
    return true;
}

static int job_end(Job *job) {
    int result;
    pid_t got;
    while ((got = waitpid(job->pid, &result, 0)) < 0 && errno == EINTR) {}
    close(job->fd);
    *job = (Job){0, -1};
    return got > 0 && WIFEXITED(result) ? WEXITSTATUS(result) : FAILED;
}

static int network(const char *action, const char **extra, size_t count) {
    Job job = {0, -1};
    return job_start(&job, action, extra, count) ? job_end(&job) : FAILED;
}

static bool cidr(const Local *local, char out[32]) {
    unsigned bits = 0; uint32_t mask = local->mask;
    char ip[INET_ADDRSTRLEN];
    while (mask & 0x80000000U) { bits++; mask <<= 1; }
    if (!bits || mask) return false;
    snprintf(out, 32, "%s/%u", ip_text(local->ip & local->mask, ip), bits);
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
    struct pollfd p[2] = {{fd, events, 0}, {quit[0], POLLIN, 0}};
    int result;
    do { result = poll(p, 2, timeout); } while (result < 0 && errno == EINTR);
    if (stopping) { errno = ECANCELED; return -1; }
    if (result == 0) errno = ETIMEDOUT;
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
    long long deadline = now_ms() + ANSWER_MS;
    while (length) {
        int remaining = (int)(deadline - now_ms());
        if (remaining <= 0) { errno = ETIMEDOUT; return -1; }
        if (wait_fd(fd, send_data ? POLLOUT : POLLIN, remaining)) return -1;
        ssize_t n = send_data ? send(fd, bytes, length, MSG_NOSIGNAL) : recv(fd, bytes, length, 0);
        if (n > 0) { bytes += n; length -= (size_t)n; continue; }
        if (n < 0 && (errno == EAGAIN || errno == EINTR)) continue;
        if (!n) errno = ECONNRESET;
        return -1;
    }
    return 0;
}

static bool handshake(int fd) {
    char hello[] = MAGIC, response[8]; unsigned char id[4];
    if (exact_io(fd, hello, 8, true) || exact_io(fd, response, 8, false)) return false;
    if (memcmp(response, MAGIC, 8)) { errno = EPROTO; return false; }
    return !exact_io(fd, id, 4, false);
}

/* ---- The car's Wi-Fi: our firewall rules and the listener stay for as long as it is up ---- */

typedef struct { Local local; int listener; bool rules; } Ap;

static bool same_local(const Local *a, const Local *b) {
    return a->ip == b->ip && a->mask == b->mask && !strcmp(a->name, b->name);
}

static bool local_up(const Local *wanted) {
    Local list[MAX_LOCAL];
    size_t n = locals(list);
    for (size_t i = 0; i < n; i++) if (same_local(&list[i], wanted)) return true;
    return false;
}

static void ap_close(Ap *ap) {
    if (ap->listener >= 0) close(ap->listener);
    ap->listener = -1;
}

/* All we changed in the network taken back. False: not sure, to be tried again. */
static bool ap_reset(Ap *ap) {
    ap_close(ap);
    ap->rules = false;
    return network("cleanup", NULL, 0) == 0;
}

/* Rules and listener for the Wi-Fi of the phone Android Auto runs with (wanted), else for the one there is.
 * check: the rules may have gone since, as when the factory loads its own again. */
static bool ap_open(Ap *ap, const Config *config, const Local *wanted, bool check) {
    Local list[MAX_LOCAL];
    const Local *wifi = NULL;
    size_t n = locals(list);
    for (size_t i = 0; i < n; i++) {
        if (!usable(config, &list[i])) continue;
        if (!wifi || same_local(&list[i], wanted ? wanted : &ap->local)) wifi = &list[i];
    }
    if (!wifi) { ap_close(ap); state("Waiting for the car's Wi-Fi", "It comes up with wireless Android Auto.", NULL, false); return false; }
    if (!same_local(wifi, &ap->local)) {
        if (ap->rules && !ap_reset(ap)) return false;
        ap_close(ap);
        ap->local = *wifi;
    } else if (ap->listener >= 0 && !check) return true;
    char local[INET_ADDRSTRLEN], subnet[32], detail[160];
    const char *args[] = {wifi->name, ip_text(wifi->ip, local), subnet};
    if (!cidr(wifi, subnet) || network("firewall", args, 3)) {
        state("Firewall setup failed", "The relay's rules could not be added. See Logs.", NULL, false);
        return false;
    }
    ap->rules = true;
    if (ap->listener < 0) {
        ap->listener = listener_socket(wifi);
        if (ap->listener < 0) {
            snprintf(detail, sizeof(detail), "Port %d on %s: %s", PORT, wifi->name, strerror(errno));
            state("Cannot listen for the phone", detail, NULL, false);
            return false;
        }
        log_line("listening on %s:%d (%s)", local, PORT, wifi->name);
    }
    return true;
}

/* ---- Meeting the phone. Either side may call: the car when Android Auto starts, the phone when its app is ready ---- */

static bool expected(const Config *config, const Local *local, uint32_t ip) {
    Peer peers[MAX_PEERS]; char detail[512];
    if (!on_link(local, ip)) return false;
    if (!config->require_aa) return !config->manual || config->manual == ip;
    size_t count = find_peers(config, peers, detail, sizeof(detail));
    for (size_t i = 0; i < count; i++) if (peers[i].local.ip == local->ip && (!peers[i].ip || peers[i].ip == ip)) return true;
    return false;
}

/* Another package's connection may be in use. Then the phone is left alone, and nothing of the network is taken. */
static bool our_turn(void) {
    if (network("first", NULL, 0) != NOT_FIRST) return true;
    held_up = true;
    state("Another connection goes first", "The head unit's internet comes from there. The link starts when it ends.", NULL, false);
    return false;
}

typedef struct { int fd; uint32_t ip; } Call;
static Call again = {-1, 0};    // a call from the phone that we were still linked with

static Call accept_call(const Ap *ap) {
    struct sockaddr_in remote = {0};
    socklen_t size = sizeof(remote);
    int fd = accept4(ap->listener, (struct sockaddr *)&remote, &size, SOCK_CLOEXEC | SOCK_NONBLOCK), one = 1;
    if (fd >= 0) setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
    return (Call){fd, ntohl(remote.sin_addr.s_addr)};
}

static int answer_phone(const Config *config, const Ap *ap, Peer *peer) {
    for (;;) {
        Call call = again.fd >= 0 ? again : accept_call(ap);
        int fd = call.fd;
        again.fd = -1;
        if (fd < 0) return -1;
        *peer = (Peer){ap->local, call.ip, "called us"};
        char ip[INET_ADDRSTRLEN]; ip_text(peer->ip, ip);
        if (!expected(config, &ap->local, peer->ip)) log_line("%s called, but Android Auto does not run with it", ip);
        else if (!our_turn()) log_line("%s called, but is not needed now", ip);
        else if (handshake(fd)) { log_line("linked with %s, which called", ip); return fd; }
        else log_line("%s called, handshake failed: %s", ip, strerror(errno));
        close(fd);
    }
}

static int call_phone(const Peer *peers, size_t count, Peer *peer) {
    for (size_t i = 0; i < count; i++) {
        if (!peers[i].ip) continue;
        *peer = peers[i];
        char ip[INET_ADDRSTRLEN], detail[160]; ip_text(peer->ip, ip);
        int fd = connect_phone(peer);
        if (fd >= 0 && handshake(fd)) { log_line("linked with %s (%s)", ip, peer->reason); return fd; }
        snprintf(detail, sizeof(detail), "%s: %s. The link starts as soon as the phone's app is ready.", ip, strerror(errno));
        if (fd >= 0) close(fd);
        state("Waiting for the phone's app", detail, peer, false);
    }
    return -1;
}

/* ---- The link ---- */

static int create_tun(void) {
    if (access("/sys/class/net/" TUN_NAME, F_OK) == 0) { errno = EEXIST; return -1; }
    int fd = open("/dev/tun", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) fd = open("/dev/net/tun", O_RDWR | O_NONBLOCK | O_CLOEXEC);
    if (fd < 0) return -1;
    struct ifreq ifr;
    memset(&ifr, 0, sizeof(ifr)); ifr.ifr_flags = IFF_TUN | IFF_NO_PI;
    strcpy(ifr.ifr_name, TUN_NAME);
    if (ioctl(fd, TUNSETIFF, &ifr) || strcmp(ifr.ifr_name, TUN_NAME)) { int saved = errno; close(fd); errno = saved; return -1; }
    int any = socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (any >= 0 && !ioctl(any, SIOCGIFINDEX, &ifr)) tun_index = ifr.ifr_ifindex;
    if (any >= 0) close(any);
    return fd;
}

static int activate(const Peer *peer) {
    Local list[MAX_LOCAL]; size_t n = locals(list), count = 3;
    char local[INET_ADDRSTRLEN], phone[INET_ADDRSTRLEN], cidrs[MAX_LOCAL][32];
    const char *args[MAX_LOCAL + 3] = {peer->local.name, ip_text(peer->local.ip, local), ip_text(peer->ip, phone)};
    for (size_t i = 0; i < n; i++) if (cidr(&list[i], cidrs[i])) args[count++] = cidrs[i];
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

/* Bytes on their way: start..end is what still has to go. */
typedef struct { size_t start, end; unsigned char data[MAX_PACKET * 4]; } Buffer;
static Buffer down, up;         // from the phone, to the phone

/* Whole packets to the TUN. 0: none left, 1: the TUN is full, -1: broken. */
static int deliver(int tun, uint64_t *total) {
    int size;
    while ((size = packet_length(down.data + down.start, down.end - down.start)) > 0 && (size_t)size <= down.end - down.start) {
        const unsigned char *packet = down.data + down.start;
        if (forwarded(packet, (size_t)size, true)) {
            ssize_t n = write(tun, packet, (size_t)size);
            if (n < 0 && (errno == EAGAIN || errno == EINTR)) return 1;
            if (n != size) return -1;
            *total += (uint64_t)size;
        }
        down.start += (size_t)size;
    }
    if (size < 0) return -1;
    // Room for the rest of a packet; moving bytes is rare, as a read seldom ends inside one at the buffer's end.
    if (down.start == down.end) down.start = down.end = 0;
    else if (sizeof(down.data) - down.end < MAX_PACKET) {
        memmove(down.data, down.data + down.start, down.end - down.start);
        down.end -= down.start; down.start = 0;
    }
    return 0;
}

/* All packets that the TUN has ready, so that they leave in one send. */
static bool collect(int tun, uint64_t *total) {
    while (sizeof(up.data) - up.end >= MTU) {
        ssize_t n = read(tun, up.data + up.end, MTU);
        if (n < 0) return errno == EAGAIN || errno == EINTR;
        if (!n) return false;
        if (forwarded(up.data + up.end, (size_t)n, false)) { up.end += (size_t)n; *total += (uint64_t)n; }
    }
    return true;
}

static bool send_up(int relay) {
    if (up.start == up.end) return true;
    ssize_t n = send(relay, up.data + up.start, up.end - up.start, MSG_NOSIGNAL);
    if (n < 0) return errno == EAGAIN || errno == EINTR;
    up.start += (size_t)n;
    if (up.start == up.end) up.start = up.end = 0;
    return true;
}

static void show_link(const Peer *peer, int result) {
    char detail[160];
    snprintf(detail, sizeof(detail), "Public IPv4 goes over the phone%s%s",
             result & NO_MANAGER ? ". NEMESIS Manager cannot use it now." : ", for NEMESIS Manager too.",
             result & SHARED_DNS ? " Some apps' DNS is set by another package." : "");
    state("Phone link active", detail, peer, true);
}

/* Carries packets until something ends the link; says what. */
static const char *forward_packets(int relay, int tun, const Ap *ap, const Peer *peer, bool require_aa,
                                   uint64_t *sent, uint64_t *received) {
    static const unsigned char heartbeat[20] = {0x45, 0, 0, 20, 0, 0, 0, 0, 0, 253};
    long long heard = now_ms(), beat = heard + HEARTBEAT_MS;
    const char *end = NULL;
    Job job = {0, -1};
    int result = DONE, dns_tries = DNS_TRIES;
    // The script sets DNS and publishes the default route that NEMESIS Manager reads. It looks at them and at the
    // firewall again after each change of routes.
    char local[INET_ADDRSTRLEN], subnet[32];
    const char *args[] = {peer->local.name, ip_text(peer->local.ip, local), subnet};
    if (!cidr(&peer->local, subnet)) return "the car's Wi-Fi address is not usable";
    routes_changed = true;
    down.start = down.end = up.start = up.end = 0;
    state("Phone link active", "Public IPv4 goes over the phone.", peer, true);
    while (!end) {
        long long now = now_ms();
        if (stopping) { end = "service stopped"; break; }
        if (aa_ended && require_aa) { end = "Android Auto ended"; break; }
        if (look) { look = false; if (!read_config().enabled) { end = "switched off in the app"; break; } }
        if (wifi_changed) { wifi_changed = false; if (!local_up(&peer->local)) { end = "the car's Wi-Fi went off"; break; } }
        if (now - heard >= DEAD_MS) { end = "nothing heard from the phone"; break; }
        if (now >= beat && up.start == up.end) {
            memcpy(up.data, heartbeat, sizeof(heartbeat)); up.end = sizeof(heartbeat);
            beat = now + HEARTBEAT_MS;
            // Some packages keep an app's DNS for good, others give it back when they see us.
            if (result & SHARED_DNS && dns_tries > 0) { dns_tries--; routes_changed = true; }
        }
        if (routes_changed && !job.pid) { routes_changed = others_changed = false; job_start(&job, "check", args, 3); }
        if (!send_up(relay)) { end = "the phone closed the link"; break; }
        int full = deliver(tun, received);
        if (full < 0) { end = "packets could not be delivered"; break; }

        bool pending = up.start != up.end;
        long long until = heard + DEAD_MS;
        if (!pending && beat < until) until = beat;
        struct pollfd p[EVENTS + 4];
        events_fill(p);
        struct pollfd *link = &p[EVENTS], *inside = link + 1, *script = link + 2, *caller = link + 3;
        *link = (struct pollfd){relay, (short)((full ? 0 : POLLIN) | (pending ? POLLOUT : 0)), 0};
        *inside = (struct pollfd){tun, (short)((pending ? 0 : POLLIN) | (full ? POLLOUT : 0)), 0};
        *script = (struct pollfd){job.fd, POLLIN, 0};
        *caller = (struct pollfd){ap->listener, POLLIN, 0};
        if (poll(p, EVENTS + 4, (int)(until > now ? until - now : 0)) < 0) {
            if (errno != EINTR) end = strerror(errno);
            continue;
        }
        events_take(p);
        if (script->revents) {
            result = job_end(&job);
            // Its own changes call for one more look. After a success that costs little and finds nothing to do; after
            // a failure it would fail for ever, so then only the changes of others count.
            hear_kernel();
            if (result & ~SHARED_DNS) routes_changed = others_changed;
            if (result & NOT_FIRST) { end = "another connection goes first"; look = true; }
            else if (result & FAILED) end = "the default route could not be taken back";
            else show_link(peer, result);
        }
        if (caller->revents) {
            // Our phone calls only when it has no link any more, as after it lost the Wi-Fi for a moment.
            Call call = accept_call(ap);
            if (call.fd >= 0 && call.ip == peer->ip) { again = call; end = "the phone called again"; continue; }
            if (call.fd >= 0) close(call.fd);
        }
        if (link->revents & POLLIN) {
            ssize_t n = recv(relay, down.data + down.end, sizeof(down.data) - down.end, 0);
            if (n > 0) { down.end += (size_t)n; heard = now_ms(); }
            else if (!n || (errno != EAGAIN && errno != EINTR)) end = "the phone closed the link";
        } else if (link->revents & (POLLERR | POLLHUP | POLLNVAL)) end = "the phone's connection broke";
        if (inside->revents & (POLLERR | POLLHUP | POLLNVAL)) end = "the TUN went away";
        else if ((inside->revents & POLLIN) && !collect(tun, sent)) end = "the TUN could not be read";
    }
    if (job.pid) job_end(&job); // one script at a time
    return end;
}

/* False: our network changes may still be there. */
static bool run_link(int relay, const Ap *ap, const Peer *peer, bool require_aa) {
    int tun = create_tun();
    held_up = true;
    if (tun < 0) state("TUN unavailable", strerror(errno), peer, false);
    else if (activate(peer)) state("Network setup failed", "The phone answered, but routes or DNS could not be set. See Logs.", peer, false);
    else {
        held_up = false;
        uint64_t sent = 0, received = 0;
        const char *why = forward_packets(relay, tun, ap, peer, require_aa, &sent, &received);
        char detail[160];
        snprintf(detail, sizeof(detail), "%s; %llu KB sent, %llu KB received", why,
                 (unsigned long long)sent / 1024, (unsigned long long)received / 1024);
        state("Link ended", detail, peer, false);
    }
    bool clean = network("routes-down", NULL, 0) == 0;
    if (tun >= 0) close(tun);
    close(relay);
    return clean;
}

static int run_daemon(void) {
    log_line("YAWL AA Tunnel %s: root service started", VERSION);
    if (!events_open()) return 1;
    Ap ap = {.listener = -1};
    bool clean = ap_reset(&ap);
    int failures = 0;
    while (!stopping) {
        Config config = read_config();
        Peer peers[MAX_PEERS], peer;
        char detail[512];
        size_t count = 0;
        int relay = -1;
        if (look) failures = 0;
        bool called = look || (held_up && others_changed && failures < SETUP_TRIES);
        if (called) held_up = false;
        look = wifi_changed = routes_changed = others_changed = false;
        if (!clean && !(clean = ap_reset(&ap))) {
            state("Recovering network state", "The last link's routes or rules could not be removed yet.", NULL, false);
        } else if (!config.enabled) {
            if (ap.rules) clean = ap_reset(&ap);
            state("Internet link off", "Enable the link in the head unit app.", NULL, false);
        } else {
            if (called) { count = find_peers(&config, peers, detail, sizeof(detail)); log_line("%s", detail); }
            if (ap_open(&ap, &config, count ? &peers[0].local : NULL, called)) {
                relay = answer_phone(&config, &ap, &peer);
                if (relay < 0 && count) { if (our_turn()) relay = call_phone(peers, count, &peer); }
                else if (relay < 0 && (called || aa_ended)) state(config.require_aa ? "Waiting for Android Auto"
                        : "Waiting for a phone on the Wi-Fi", "The link starts by itself.", NULL, false);
            }
        }
        if (relay >= 0) {
            long long began = now_ms();
            clean = run_link(relay, &ap, &peer, config.require_aa);
            failures = held_up ? failures + 1 : 0;
            // Call the phone back after a link that worked. After a short one it is the phone's turn.
            if (now_ms() - began > DEAD_MS && !aa_ended) look = true;
            continue;
        }

        struct pollfd p[EVENTS + 1];
        events_fill(p);
        p[EVENTS] = (struct pollfd){ap.listener, POLLIN, 0};
        if (poll(p, EVENTS + 1, -1) > 0) events_take(p);
    }
    ap_reset(&ap);
    log_line("root service stopped");
    return 0;
}

int main(int argc, char **argv) {
    if (argc == 2 && !strcmp(argv[1], "--version")) { puts(VERSION); return 0; }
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
    // The lock comes free as soon as an earlier service, or the guard cleaning up after it, is done.
    struct sigaction interrupt = {.sa_handler = signal_nothing};
    sigaction(SIGALRM, &interrupt, NULL);
    alarm(LOCK_SECONDS);
    int busy = flock(lock, LOCK_EX);
    alarm(0);
    if (busy) { log_line("service or recovery cleanup already running"); close(lock); return 1; }
    if (cleanup) { int rc = network("cleanup", NULL, 0); close(lock); return rc; }
    if (argc != 4) { close(lock); return 2; }
    prefs = argv[3];
    if (pipe2(quit, O_CLOEXEC | O_NONBLOCK)) { close(lock); return 1; }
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
        close(lock); _exit(0);
    }
    close(watchdog[0]);
    int rc = run_daemon();
    close(watchdog[1]);
    int status; while (waitpid(guard, &status, 0) < 0 && errno == EINTR) {}
    close(lock); return rc;
}
