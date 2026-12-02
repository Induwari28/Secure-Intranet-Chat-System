# Member 3 - how to build, run and test

## 1. One-time: create a dev keystore (stays on your machine, git-ignored)
```bash
mkdir -p src/main/resources/certificates && cd src/main/resources/certificates
keytool -genkeypair -alias chat-server -keyalg RSA -keysize 2048 -validity 365 -storetype PKCS12 \
  -keystore server-keystore.p12 -storepass changeit -dname "CN=localhost" -ext "SAN=dns:localhost,ip:127.0.0.1"
keytool -exportcert -alias chat-server -keystore server-keystore.p12 -storepass changeit -rfc -file server.crt
keytool -importcert -alias chat-server -file server.crt -noprompt -keystore client-truststore.p12 -storetype PKCS12 -storepass changeit
cd ../../../..
```
(On Windows, run the same keytool commands in one line each; `mkdir` works too.)

## 2. Run the tests (no keystore needed)
```bash
mvn test
```

## 3. Run the server and clients
Easiest: run these `main` classes from IntelliJ / Eclipse from the project root:
- `com.corporatechat.server.ServerMain`  (set environment variable `ADMIN_TOKEN=pick-something`)
- `com.corporatechat.client.SmokeClient` with program arguments `alice test` (start a second one with `bob test`)

From a terminal:
```bash
mvn -q compile dependency:build-classpath -Dmdep.outputFile=cp.txt
# Linux/macOS
ADMIN_TOKEN=pick-something java -cp "target/classes:$(cat cp.txt)" com.corporatechat.server.ServerMain
java -cp "target/classes:$(cat cp.txt)" com.corporatechat.client.SmokeClient alice test
# Windows PowerShell: $env:ADMIN_TOKEN="pick-something"; java -cp "target/classes;$(Get-Content cp.txt)" ...
```
In a SmokeClient: text = broadcast, `/dm bob hi` = direct message, `/hist budget` = history search.

## 4. Admin console (the NIO part)
Connect with `nc 127.0.0.1 5444` (Windows: `ncat`, or PuTTY/telnet in raw mode), then:
`AUTH pick-something`, `STATUS`, `USERS`, `BROADCAST text`, `KICK bob`, `SHUTDOWN`

## 5. Git
```bash
git checkout -b feature/concurrency-routing
git add .
git status          # must NOT list *.p12, *.crt or cp.txt
git commit -m "M3: virtual-thread server, message router, NIO admin console, tests"
git push -u origin feature/concurrency-routing    # then open a Pull Request on GitHub
```

## 6. Temporary parts (remove when M2 / M5 merge)
`concurrency/stub/StubPorts.java`, `client/SmokeClient.java`, and the stub wiring in `server/ServerMain.java`.
Enable the real adapters with the steps in `docs/pending-adapters/README.md`.
