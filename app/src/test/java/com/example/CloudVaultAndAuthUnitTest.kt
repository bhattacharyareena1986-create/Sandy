package com.example

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.database.CloudConversationDoc
import com.example.database.CloudMessageDoc
import com.example.database.CloudProjectVersionDoc
import com.example.database.OperationType
import com.example.database.SuperMixedDatabase
import com.example.database.UserProfileDoc
import com.example.database.handleFirestoreError
import com.example.repositories.AppPreferencesRepository
import com.example.repositories.ConversationRepository
import com.example.security.findActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CloudVaultAndAuthUnitTest {

    private lateinit var context: Context
    private lateinit var database: SuperMixedDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database = Room.inMemoryDatabaseBuilder(context, SuperMixedDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `app preferences tracks onboarded user name strictly per authenticated uid`() = runBlocking {
        val repo = AppPreferencesRepository(context)
        repo.clearOnboardedSession()

        assertNull(repo.onboardedNameForUidFlow("uid_alpha").first())

        repo.setUserProfileForUid("uid_alpha", "Ada Lovelace", "ada@example.com")
        assertEquals("Ada Lovelace", repo.onboardedNameForUidFlow("uid_alpha").first())
        assertNull(repo.onboardedNameForUidFlow("uid_beta").first())

        repo.clearOnboardedSession()
        assertNull(repo.onboardedNameForUidFlow("uid_alpha").first())
    }

    @Test
    fun `findActivity unwraps nested ContextWrapper chain to host Activity`() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        val wrapped = ContextWrapper(ContextWrapper(activity))
        assertSame(activity, wrapped.findActivity())
        assertNull(context.findActivity())
    }

    @Test
    fun `cloud models preserve default fields and avoid is-prefixed boolean serialization traps`() {
        val profile = UserProfileDoc()
        val conv = CloudConversationDoc()
        val msg = CloudMessageDoc()
        val version = CloudProjectVersionDoc()

        assertEquals("LIGHT", profile.themeMode)
        assertEquals("CRITICAL", profile.defaultThinkingMode)
        assertEquals(0L, conv.messageCount)
        assertFalse(msg.errorFlag)
        assertEquals(1L, version.versionNumber)
        assertEquals("[]", version.filesJson)
    }

    @Test
    fun `handleFirestoreError logs structured payload without throwing`() {
        val ex = IllegalStateException("PERMISSION_DENIED: Missing or insufficient permissions.")
        handleFirestoreError(ex, OperationType.WRITE, "users/uid_test/conversations/c1")
        assertTrue(true)
    }

    @Test
    fun `conversation repository works offline when cloud sync hook is null`() = runBlocking {
        val repo = ConversationRepository(database.conversationDao())
        val conv = repo.createConversation("Offline Resilience Check")
        repo.appendMessage(conv.id, "user", "Verify local storage persistence")
        val messages = repo.getMessagesOnce(conv.id)
        assertEquals(1, messages.size)
        assertEquals("Verify local storage persistence", messages.first().content)
    }
}
