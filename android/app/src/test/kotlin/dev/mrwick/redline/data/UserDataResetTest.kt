package dev.mrwick.redline.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDataResetTest {
    @Test fun resetAllCallsEveryClearer() = runBlocking {
        val called = mutableListOf<Int>()
        UserDataReset(List(6) { i -> DataClearer { called += i } }).resetAll()
        assertEquals(listOf(0, 1, 2, 3, 4, 5), called)
    }

    @Test fun failureDoesNotSkipLaterClearersAndIsRethrown() = runBlocking {
        val called = mutableListOf<Int>()
        val reset = UserDataReset(
            listOf(
                DataClearer { called += 0; error("boom") },
                DataClearer { called += 1 },
            ),
        )
        val threw = runCatching { reset.resetAll() }.exceptionOrNull()
        assertEquals(listOf(0, 1), called)
        assertTrue(threw is IllegalStateException)
    }
}
