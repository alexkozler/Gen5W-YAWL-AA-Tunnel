/*
 * Copyright (C) 2017 Genymobile
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Modified for YAWL AA Tunnel: Restrict destinations to public IPv4 addresses and bound the connection count.

package com.genymobile.gnirehtet.relay;

import java.io.IOException;
import java.nio.channels.Selector;
import java.util.ArrayList;
import java.util.List;
import com.yawl.aatunnel.Routes;

public class Router {

    private static final String TAG = Router.class.getSimpleName();
    // each takes about 330 KB of the phone's memory
    private static final int MAX_CONNECTIONS = 256;

    private final Client client;
    private final Selector selector;

    // there are typically only few connections per client, HashMap would be less efficient
    private final List<Connection> connections = new ArrayList<>();

    public Router(Client client, Selector selector) {
        this.client = client;
        this.selector = selector;
    }

    public void sendToNetwork(IPv4Packet packet) {
        if (!packet.isValid()) {
            Log.w(TAG, "Dropping invalid packet");
            if (Log.isVerboseEnabled()) {
                Log.v(TAG, Binary.buildPacketString(packet.getRaw()));
            }
            return;
        }
        try {
            Connection connection = getConnection(packet.getIpv4Header(), packet.getTransportHeader());
            connection.sendToNetwork(packet);
        } catch (IOException e) {
            Log.e(TAG, "Cannot create connection, dropping packet", e);
        }
    }

    private Connection getConnection(IPv4Header ipv4Header, TransportHeader transportHeader) throws IOException {
        ConnectionId id = ConnectionId.from(ipv4Header, transportHeader);
        if (!Routes.isPublic(id.getDestinationIp() & 0xffffffffL)) {
            throw new IOException("Local destinations are excluded");
        }
        Connection connection = find(id);
        if (connection == null) {
            if (connections.size() >= MAX_CONNECTIONS) dropLongestIdle();
            connection = createConnection(id, ipv4Header, transportHeader);
            connections.add(connection);
        }
        return connection;
    }

    /** Room for a new connection: a datagram socket that waits for nothing gives way. TCP connections stay. */
    private void dropLongestIdle() throws IOException {
        UDPConnection oldest = null;
        for (Connection connection : connections) {
            if (!(connection instanceof UDPConnection)) continue;
            UDPConnection datagrams = (UDPConnection) connection;
            if (oldest == null || datagrams.idleSince() < oldest.idleSince()) oldest = datagrams;
        }
        if (oldest == null) throw new IOException("Relay connection limit reached");
        oldest.close();
    }

    private Connection createConnection(ConnectionId id, IPv4Header ipv4Header, TransportHeader transportHeader) throws IOException {
        IPv4Header.Protocol protocol = id.getProtocol();
        if (protocol == IPv4Header.Protocol.UDP) {
            return new UDPConnection(id, client, selector, ipv4Header, (UDPHeader) transportHeader);
        }
        if (protocol == IPv4Header.Protocol.TCP) {
            return new TCPConnection(id, client, selector, ipv4Header, (TCPHeader) transportHeader);
        }
        throw new UnsupportedOperationException("Unsupported protocol: " + protocol);
    }

    private Connection find(ConnectionId id) {
        for (Connection connection : connections) {
            if (id.equals(connection.getId())) {
                return connection;
            }
        }
        return null;
    }

    public void clear() {
        for (Connection connection : connections) {
            connection.disconnect();
        }
        connections.clear();
    }

    public void remove(Connection connection) {
        if (!connections.remove(connection)) {
            throw new AssertionError("Removed a connection unknown from the router");
        }
    }

    public void cleanExpiredConnections() {
        for (int i = connections.size() - 1; i >= 0; --i) {
            Connection connection = connections.get(i);
            if (connection.isExpired()) {
                Log.d(TAG, "Remove expired connection: " + connection.getId());
                connection.disconnect();
                connections.remove(i);
            }
        }
    }
}
