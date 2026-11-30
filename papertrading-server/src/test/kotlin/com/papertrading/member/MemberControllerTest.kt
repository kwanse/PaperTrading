package com.papertrading.member

import com.papertrading.api.ApiErrors
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.http.MediaType.APPLICATION_JSON
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.springframework.mock.web.MockHttpSession
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class MemberControllerTest {
    companion object {
        @Container @JvmStatic val postgres = PostgreSQLContainer<Nothing>("postgres:17-alpine")
    }

    private lateinit var jdbc: JdbcClient
    private lateinit var api: MockMvc
    private val credentials = """{"loginId":"Trader","password":"test password"}"""
    private val sessionPath = "/api/members/session"
    private val nicknamePath = "/api/members/me/nickname"

    @BeforeAll
    fun setUpApi() {
        val source = DriverManagerDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
        Flyway.configure().dataSource(source).load().migrate()
        jdbc = JdbcClient.create(source)
        val members = MemberService(jdbc, MemberConfiguration().passwordEncoder())
        api = MockMvcBuilders.standaloneSetup(MemberController(members))
            .setControllerAdvice(ApiErrors())
            .build()
    }

    @BeforeEach
    fun clearMembers() {
        jdbc.sql("DELETE FROM members").update()
    }

    @Test
    fun `signup with only credentials signs in and nickname survives logout and login`() {
        val signup = register(credentials).andExpect {
            status { isCreated() }
            jsonPath("$.nickname") { value("Trader") }
            jsonPath("$.passwordHash") { doesNotExist() }
        }.andReturn().request.getSession(false) as MockHttpSession
        val hash = jdbc.sql("SELECT password_hash FROM members").query(String::class.java).single()
        assertThat(MemberConfiguration().passwordEncoder().matches("test password", hash)).isTrue()

        api.patch(nicknamePath) {
            session = signup
            contentType = APPLICATION_JSON
            content = """{"nickname":"연습 투자자"}"""
        }.andExpect { status { isOk() } }
        api.get(sessionPath) { session = signup }.andExpect {
            jsonPath("$.nickname") { value("연습 투자자") }
            header { string("Cache-Control", "no-store") }
        }
        api.delete(sessionPath) { session = signup }.andExpect { status { isNoContent() } }
        assertThat(signup.isInvalid).isTrue()
        api.get(sessionPath).andExpect { status { isNoContent() } }

        val previous = MockHttpSession()
        val signedIn = api.post(sessionPath) {
            contentType = APPLICATION_JSON
            content = credentials
            session = previous
        }.andExpect {
            status { isOk() }
            jsonPath("$.nickname") { value("연습 투자자") }
        }.andReturn().request.getSession(false)
        assertThat(previous.isInvalid).isTrue()
        assertThat(signedIn?.id).isNotEqualTo(previous.id)
    }

    @Test
    fun `case variants conflict while different members can share a nickname`() {
        register(credentials).andExpect { status { isCreated() } }
        register(credentials.replace("Trader", "trADER")).andExpect { status { isConflict() } }
        register("""{"loginId":"other","password":"test password","nickname":"Trader"}""").andExpect {
            status { isCreated() }
            jsonPath("$.nickname") { value("Trader") }
        }
    }

    @Test
    fun `invalid input is rejected and failed authentication cannot change a nickname`() {
        register(credentials.replace("Trader", "   ")).andExpect { status { isBadRequest() } }
        register(credentials.replace("test password", "short")).andExpect { status { isBadRequest() } }
        register(credentials).andExpect { status { isCreated() } }
        api.post(sessionPath) {
            contentType = APPLICATION_JSON
            content = credentials.replace("test password", "wrong password")
        }.andExpect { status { isUnauthorized() } }
        api.patch(nicknamePath) {
            contentType = APPLICATION_JSON
            content = """{"nickname":"다른 이름"}"""
        }.andExpect { status { isUnauthorized() } }
    }

    private fun register(body: String) = api.post("/api/members") {
        contentType = APPLICATION_JSON
        content = body
    }
}
