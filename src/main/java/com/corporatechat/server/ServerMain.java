package com.corporatechat.server;

import com.corporatechat.concurrency.M3_ConnectionOrchestrator;
import com.corporatechat.concurrency.MessageRouter;
import com.corporatechat.concurrency.admin.AdminConsoleServer;
import com.corporatechat.concurrency.stub.StubPorts;
import com.corporatechat.security.M1_SecurityManager;

public class ServerMain {
    public static void main(String[] args) throws Exception {
        var ss = new M1_SecurityManager(5443).getServerSocket();   // call ONCE

        // TODO(integration): replace the stubs with the real adapters once M2 and M5 are merged
        //   (see concurrency/adapters): new M2CryptoAdapter(...), new M5Adapter(...)
        var sink = new StubPorts.InMemorySink();
        var router = new MessageRouter(StubPorts.CRYPTO);
        var orch = new M3_ConnectionOrchestrator(ss, StubPorts.CRYPTO, StubPorts.AUTH, sink, router);

        var admin = new AdminConsoleServer(5444, router, orch, AdminConsoleServer.tokenFromEnvironment());
        orch.onStop(admin::stop);        // shutdown step 1 also closes the admin port

        orch.start();                    // Ctrl+C triggers the shutdown hook
        admin.start();
        System.out.println("[server] chat on 5443 (TLS), admin on 127.0.0.1:5444");
    }
}
