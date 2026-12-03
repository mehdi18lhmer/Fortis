package com.fortis;

import org.junit.jupiter.api.Test;

import com.fortis.support.IntegrationTest;

/** The whole app starts against a real PostgreSQL, and all Flyway migrations apply. */
@IntegrationTest
class CoreApplicationTests {

	@Test
	void contextLoads() {
	}

}
