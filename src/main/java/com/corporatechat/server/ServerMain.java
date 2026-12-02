package com.corporatechat.server;

import com.corporatechat.concurrency.*;
import com.corporatechat.concurrency.adapters.M5Adapter;
import com.corporatechat.concurrency.admin.AdminConsoleServer;
import com.corporatechat.concurrency.stub.StubPorts;
import com.corporatechat.database.DatabaseManager;
import com.corporatechat.security.M1_SecurityManager;

import java.util.List;

/**
 * Server entry point. Environment variables:
 *   ADMIN_TOKEN        (required) token for the NIO admin console
 *   DB_URL, DB_USER, DB_PASSWORD   (optional) M5 database settings; default is a local H2 file in ./data
 *   SEED_DEMO_USERS=true           (optional) create users alice, bob, carol if missing, for demos
 *   DEMO_PASSWORD                  (optional) password for the seeded users
 */
public class ServerMain {
    public static void main(String[] args) throws Exception {
        var ss = new M1_SecurityManager(5443).getServerSocket();   // call ONCE

        var dbManager = new DatabaseManager();                     // M5: PBKDF2 auth, H2 + HikariCP, async tasks
        if ("true".equalsIgnoreCase(System.getenv("SEED_DEMO_USERS"))) seedDemoUsers(dbManager);
        var db = new M5Adapter(dbManager);                         // is both ChatPorts.Auth and ChatPorts.MessageSink

        // TODO(M2): replace StubPorts.CRYPTO with an adapter over M2's engine once it exists.
        //           Until then frames are NOT encrypted at application level (TLS still protects the link).
        var crypto = StubPorts.CRYPTO;
        var router = new MessageRouter(crypto);
        var orch = new M3_ConnectionOrchestrator(ss, crypto, db, db, router);

        var admin = new AdminConsoleServer(5444, router, orch, AdminConsoleServer.tokenFromEnvironment());
        orch.onStop(admin::stop);        // shutdown step 1 also closes the admin port

        orch.start();                    // Ctrl+C triggers the shutdown hook
        admin.start();
        System.out.println("[server] chat on 5443 (TLS), admin on 127.0.0.1:5444");
    }

    private static void seedDemoUsers(DatabaseManager db) throws Exception {
        String password = System.getenv().getOrDefault("DEMO_PASSWORD", "demo-password");
        for (String user : List.of("alice", "bob", "carol")) {
            if (!db.userExists(user)) db.registerUser(user, password, "USER");
        }
        System.out.println("[server] demo users ready: alice, bob, carol");
    }
}
