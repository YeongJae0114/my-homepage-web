package com.myhome.backend.domain.alex;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Limits that hold across restarts. */
@Component
@RequiredArgsConstructor
class AlexCounter {

	private final JdbcClient jdbcClient;

	/** Counts the amount and returns true, or leaves everything as it is when that would go over the limit. */
	synchronized boolean take(String name, int amount, int limit) {
		if (jdbcClient.sql("select count(*) from alex_counters where name = ?").param(name).query(Integer.class).single() == 0) {
			jdbcClient.sql("insert into alex_counters (name, used) values (?, 0)").param(name).update();
		}
		return jdbcClient.sql("update alex_counters set used = used + ? where name = ? and used + ? <= ?")
				.params(amount, name, amount, limit)
				.update() == 1;
	}

	int current(String name) {
		return jdbcClient.sql("select used from alex_counters where name = ?")
				.param(name)
				.query(Integer.class)
				.optional()
				.orElse(0);
	}
}
