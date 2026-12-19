package com.ligeirinho.filtrocorridas

import com.ligeirinho.filtrocorridas.analytics.AppAnalytics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppAnalyticsTest {

    private class FakeDedupStore : AppAnalytics.DedupStore {
        private val marked = HashSet<String>()
        override fun markOnce(key: String): Boolean = marked.add(key)
    }

    private class FakeSink : AppAnalytics.EventSink {
        val events = mutableListOf<Pair<String, Map<String, Any>>>()
        override fun log(eventName: String, params: Map<String, Any>) {
            events.add(eventName to params)
        }
    }

    @Test
    fun newGoogleSignupWithTrialFiresSignUpLoginAndStartTrialOnce() {
        val store = FakeDedupStore()
        val sink = FakeSink()
        val engine = AppAnalytics.Engine(store, sink, dist = "play")

        engine.onAuthSuccess(method = AppAnalytics.METHOD_GOOGLE, isNewAccount = true, trialActive = true, trialDays = 7)
        // Second call (e.g. app restart / re-login) must NOT double-count sign_up or start_trial
        engine.onAuthSuccess(method = AppAnalytics.METHOD_GOOGLE, isNewAccount = true, trialActive = true, trialDays = 7)

        val names = sink.events.map { it.first }
        assertEquals(listOf("sign_up", "login", "start_trial", "login"), names)
        assertEquals(mapOf("method" to "google", "dist" to "play"), sink.events[0].second)
        assertEquals(mapOf("dist" to "play", "method" to "google", "trial_days" to 7), sink.events[2].second)
    }

    @Test
    fun filterActivatedDedupesAcrossServiceRestarts() {
        val store = FakeDedupStore()
        val sink = FakeSink()
        val engine = AppAnalytics.Engine(store, sink, dist = "play")

        assertTrue(engine.logFilterActivatedOnce())
        assertFalse(engine.logFilterActivatedOnce())
        assertFalse(engine.logFilterActivatedOnce())

        assertEquals(1, sink.events.size)
        assertEquals("filter_activated", sink.events[0].first)
        assertEquals(mapOf("dist" to "play"), sink.events[0].second)
    }

    @Test
    fun offerAndPlanMilestonesSurviveRestartsWithoutCollectingRideData() {
        val store = FakeDedupStore()
        val sink = FakeSink()
        repeat(2) {
            val engine = AppAnalytics.Engine(store, sink, "play")
            for (milestone in AppAnalytics.Milestone.entries) {
                assertEquals(it == 0, engine.logOnce(milestone))
                assertFalse(engine.logOnce(milestone))
            }
        }
        assertEquals(listOf("first_offer_evaluated", "plans_viewed", "subscribe_tapped"), sink.events.map { it.first })
        assertTrue(sink.events.all { it.second == mapOf("dist" to "play") })
    }

    @Test
    fun neverLeaksPiiWhenUnknownMethodIsPassed() {
        val store = FakeDedupStore()
        val sink = FakeSink()
        val engine = AppAnalytics.Engine(store, sink, dist = "sideload")

        engine.onAuthSuccess(method = "driver@example.com", isNewAccount = true, trialActive = true, trialDays = 7)

        for ((_, params) in sink.events) {
            assertFalse("Params must never contain email/PII", params.values.any { it.toString().contains("@") })
            assertFalse(params.containsKey("email"))
            assertFalse(params.containsKey("phone"))
            assertFalse(params.containsKey("name"))
            assertFalse(params.containsKey("sub"))
            if (params.containsKey("method")) {
                assertEquals("email", params["method"])
            }
        }
    }

    @Test
    fun existingUserLoginWithoutTrialOnlyLogsLogin() {
        val store = FakeDedupStore()
        val sink = FakeSink()
        val engine = AppAnalytics.Engine(store, sink, dist = "play")

        engine.onAuthSuccess(method = AppAnalytics.METHOD_EMAIL, isNewAccount = false, trialActive = false)

        assertEquals(1, sink.events.size)
        assertEquals("login", sink.events[0].first)
        assertEquals(mapOf("method" to "email", "dist" to "play"), sink.events[0].second)
    }
}
