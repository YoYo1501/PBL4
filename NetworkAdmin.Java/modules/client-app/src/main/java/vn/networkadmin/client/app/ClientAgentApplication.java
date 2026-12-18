package vn.networkadmin.client.app;

import vn.networkadmin.client.config.ClientDependencyConfig;
import vn.networkadmin.client.runtime.ClientAgentRuntime;
import vn.networkadmin.client.presentation.screenshare.ClientScreenShareWindow;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/** Client process entry point; dependency construction is delegated to ClientDependencyConfig. */
public final class ClientAgentApplication {
    private ClientAgentApplication() { }

    public static void main(String[] args) throws InterruptedException {
        Map<String, String> localEnvironment = localEnvironment();
        String host = setting(args, "host", "NETWORKADMIN_SERVER_HOST", "127.0.0.1", localEnvironment);
        if (isWildcardAddress(host)) {
            throw new IllegalArgumentException(
                    "Client cannot connect to " + host + ". Set NETWORKADMIN_SERVER_HOST to 127.0.0.1 or the Admin machine's LAN IP.");
        }
        int port;
        try { port = Integer.parseInt(setting(args, "port", "NETWORKADMIN_SERVER_PORT", "5000", localEnvironment)); }
        catch (NumberFormatException error) { throw new IllegalArgumentException("Server port must be a number.", error); }
        String fingerprint = setting(args, "fingerprint", "NETWORKADMIN_TLS_SERVER_SHA256", null, localEnvironment);
        if (fingerprint == null || fingerprint.isBlank())
            throw new IllegalArgumentException("Set NETWORKADMIN_TLS_SERVER_SHA256 to the Admin certificate SHA-256 fingerprint.");
        String clientName = hostname();
        ClientScreenShareWindow screenShareWindow = new ClientScreenShareWindow(host, port);
        ClientDependencyConfig dependencies = new ClientDependencyConfig(host, port, fingerprint,
                ClientAgentRuntime.localClientId(), clientName, screenShareWindow, screenShareWindow, screenShareWindow,
                screenShareWindow::chatReceived, screenShareWindow::setChatSender);
        CountDownLatch stopped = new CountDownLatch(1);
        screenShareWindow.setDisconnectAction(() -> {
            dependencies.close();
            stopped.countDown();
        });
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            screenShareWindow.close();
        }, "network-admin-client-shutdown"));
        dependencies.runtime().start();
        System.out.printf("NetworkAdmin Client started; connecting to %s:%d. Press Ctrl+C to stop.%n", host, port);
        stopped.await();
    }

    private static String setting(String[] args, String name, String environment, String fallback,
                                  Map<String, String> localEnvironment) {
        String prefix = "--" + name + "=";
        for (String argument : args) if (argument.startsWith(prefix)) return argument.substring(prefix.length());
        String value = System.getenv(environment);
        if (value == null || value.isBlank()) value = localEnvironment.get(environment);
        return value == null || value.isBlank() ? fallback : value;
    }

    /** Loads machine-local settings so direct IDE Run/Debug works like the Admin entry point. */
    private static Map<String, String> localEnvironment() {
        Path directory = Path.of("").toAbsolutePath().normalize();
        while (directory != null) {
            List<Path> candidates = List.of(
                    directory.resolve(".env.local"),
                    directory.resolve("NetworkAdmin.Java/.env.local"),
                    directory.resolve("NetworkAdminTool/NetworkAdmin.Java/.env.local"));
            for (Path candidate : candidates) {
                if (!Files.isRegularFile(candidate)) continue;
                try {
                    Map<String, String> values = new HashMap<>();
                    for (String line : Files.readAllLines(candidate)) {
                        String trimmed = line.trim();
                        if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
                        int separator = trimmed.indexOf('=');
                        if (separator < 1) continue;
                        String key = trimmed.substring(0, separator).trim();
                        String value = trimmed.substring(separator + 1).trim();
                        if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\""))
                                || (value.startsWith("'") && value.endsWith("'")))) {
                            value = value.substring(1, value.length() - 1);
                        }
                        values.put(key, value);
                    }
                    return values;
                } catch (IOException ignored) {
                    // Environment variables and launch arguments remain available if the local file cannot be read.
                }
            }
            directory = directory.getParent();
        }
        return Map.of();
    }

    private static String hostname() {
        try { return InetAddress.getLocalHost().getHostName(); }
        catch (Exception error) { return System.getenv().getOrDefault("COMPUTERNAME", "NetworkAdmin Client"); }
    }

    private static boolean isWildcardAddress(String host) {
        return "0.0.0.0".equals(host) || "::".equals(host) || "0:0:0:0:0:0:0:0".equals(host);
    }
}
