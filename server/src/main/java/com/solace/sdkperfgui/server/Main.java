package com.solace.sdkperfgui.server;

import java.awt.Desktop;
import java.awt.desktop.AppReopenedListener;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;

public final class Main {
	private Main() {
	}

	public static void main(String[] args) throws Exception {
		// packaged, both sit next to this jar; when run from source, Gradle says where they are
		Path here = Path.of(Main.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getParent();
		ClientManager manager = new ClientManager(
				Path.of(System.getProperty("sdkperf.lib", here.resolve("sdkperf").toString())),
				Path.of(System.getProperty("client.jar", here.resolve("client/client.jar").toString())));
		ApiServer server = new ApiServer(manager, Integer.getInteger("port", 0),
				() -> new Thread(() -> System.exit(0)).start());
		Runtime.getRuntime().addShutdownHook(new Thread(manager::shutdown));
		server.start();
		System.out.println("SDKPerf GUI is running at " + server.url());
		if (!"false".equals(System.getProperty("open.browser"))) {
			openBrowser(server.url());
		}
		Thread.currentThread().join();
	}

	private static void openBrowser(String url) {
		try {
			Desktop desktop = Desktop.getDesktop();
			if (desktop.isSupported(Desktop.Action.APP_EVENT_REOPENED)) {
				// clicking the Mac app again brings back a page that was closed
				desktop.addAppEventListener((AppReopenedListener) e -> browse(desktop, url));
			}
			browse(desktop, url);
		} catch (UnsupportedOperationException e) {
			System.out.println("Open that address in a browser on this computer.");
		}
	}

	private static void browse(Desktop desktop, String url) {
		try {
			desktop.browse(URI.create(url));
		} catch (IOException e) {
			System.out.println("Could not open a browser: " + e.getMessage());
		}
	}
}
