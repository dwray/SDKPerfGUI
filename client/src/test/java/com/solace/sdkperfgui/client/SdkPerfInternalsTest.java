package com.solace.sdkperfgui.client;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import com.solacesystems.pubsub.sdkperf.SDKPerf_java;

class SdkPerfInternalsTest {
	/** SdkPerfClient sets this private flag; without it a stop would lose the final statistics. */
	@Test
	void fromMainFlagStillExists() throws Exception {
		assertEquals(boolean.class, SDKPerf_java.class.getDeclaredField("fromMain").getType());
	}
}
