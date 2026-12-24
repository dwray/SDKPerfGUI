package com.solace.sdkperfgui.server;

import com.fasterxml.jackson.annotation.JsonInclude;

/** One client in a scenario. Its settings hold only what differs from the scenario's defaults. */
public class ClientConfig {
	public String id;
	public String name;
	/** The ready-made demo this client belongs to, or null if it is one of the user's own. */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public String demo;
	public Settings settings = new Settings();
}
