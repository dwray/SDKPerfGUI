package com.solace.sdkperfgui.server;

import java.util.ArrayList;
import java.util.List;

/** Everything needed to recreate a demo: shared defaults plus any number of clients. */
public class Scenario {
	public Settings defaults = Settings.initialDefaults();
	public List<ClientConfig> clients = new ArrayList<>();
}
