package com.yawl.aatunnel.hu;

import android.view.View;
import java.util.ArrayList;
import java.util.List;

final class AboutPage extends Page {
    AboutPage(MainActivity a) { super(a); }
    @Override String name() { return "About"; }

    @Override View make() {
        View v = list();
        List<Row> out = new ArrayList<Row>();
        out.add(Row.tall("YAWL AA Tunnel", "Version " + Ui.versionName(a)));
        out.add(Row.note("Shares your Android phone's cellular internet with the head unit using the wireless Android Auto Wi-Fi link. Requires the YAWL AA Tunnel phone companion."));
        out.add(Row.note("The NEMESIS service creates temporary IPv4 routes, DNS and firewall rules while the tunnel is connected. Android Auto continues to use the car's projection network."));
        out.add(Row.note("Logs shows the service output. Copy to USB saves the logs and a network snapshot for troubleshooting."));
        rows.show(out);
        return v;
    }
}
