package com.papertrading.member

import com.jayway.jsonpath.JsonPath
import com.papertrading.api.ApiErrors
import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.hamcrest.Matchers.not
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
import java.util.UUID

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
            jsonPath("$.passwordHash") { doesNotExist() }
        }.andReturn()
        val nickname = JsonPath.read<String>(signup.response.getContentAsString(Charsets.UTF_8), "$.nickname")
        assertThat(nickname).isNotBlank().isNotEqualToIgnoringCase("Trader").hasSizeLessThanOrEqualTo(20)
        val owner = signup.request.getSession(false) as MockHttpSession
        api.get(sessionPath) { session = owner }.andExpect { jsonPath("$.nickname") { value(nickname) } }
        val hash = jdbc.sql("SELECT password_hash FROM members").query(String::class.java).single()
        assertThat(MemberConfiguration().passwordEncoder().matches("test password", hash)).isTrue()

        api.patch(nicknamePath) {
            session = owner
            contentType = APPLICATION_JSON
            content = """{"nickname":"연습 투자자"}"""
        }.andExpect { status { isOk() } }
        api.get(sessionPath) { session = owner }.andExpect {
            jsonPath("$.nickname") { value("연습 투자자") }
            header { string("Cache-Control", "no-store") }
        }
        api.delete(sessionPath) { session = owner }.andExpect { status { isNoContent() } }
        assertThat(owner.isInvalid).isTrue()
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
        val first = register(credentials).andExpect { status { isCreated() } }.andReturn()
        val nickname = JsonPath.read<String>(first.response.getContentAsString(Charsets.UTF_8), "$.nickname")
        register(credentials.replace("Trader", "trADER")).andExpect { status { isConflict() } }
        val other = register("""{"loginId":"other","password":"test password","nickname":"직접 입력"}""").andExpect {
            status { isCreated() }
            jsonPath("$.nickname") { value(not("직접 입력")) }
        }.andReturn().request.getSession(false) as MockHttpSession
        api.patch(nicknamePath) {
            session = other
            contentType = APPLICATION_JSON
            content = """{"nickname":"$nickname"}"""
        }.andExpect {
            status { isOk() }
            jsonPath("$.loginId") { value("other") }
        }
        assertThat(jdbc.sql("SELECT count(*) FROM members WHERE nickname = ?").param(nickname)
            .query(Int::class.java).single()).isEqualTo(2)
    }

    @Test
    fun `invalid input is rejected and failed authentication cannot change a nickname`() {
        register(credentials.replace("Trader", "")).andExpect { status { isBadRequest() } }
        register(credentials.replace("test password", "")).andExpect { status { isBadRequest() } }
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

    @Test
    fun `credentials have no application length or character format restrictions`() {
        val longId = List(160) { UUID.randomUUID().toString() }.joinToString("")
        val examples = listOf(" 한글 이메일+🐳@예시.한국 " to "1", longId to "긴 비밀번호! ".repeat(50))
        for ((loginId, password) in examples) {
            val body = """{"loginId":"$loginId","password":"$password"}"""
            register(body).andExpect {
                status { isCreated() }
                jsonPath("$.loginId") { value(loginId) }
            }
            register(body).andExpect { status { isConflict() } }
            val signedIn = api.post(sessionPath) {
                contentType = APPLICATION_JSON
                content = body
            }.andExpect { status { isOk() } }.andReturn().request.getSession(false) as MockHttpSession
            withdraw(signedIn, password).andExpect { status { isNoContent() } }
        }
    }

    @Test
    fun `withdrawal requires a session and the current password`() {
        val owner = register(credentials).andReturn().request.getSession(false) as MockHttpSession
        withdraw(null).andExpect { status { isUnauthorized() } }
        withdraw(owner, "incorrect password").andExpect { status { isForbidden() } }
        api.get(sessionPath) { session = owner }.andExpect {
            status { isOk() }
            jsonPath("$.loginId") { value("trader") }
        }
    }

    @Test
    fun `withdrawal deletes only the current account and old sessions cannot access a reused login ID`() {
        val owner = register(credentials).andReturn().request.getSession(false) as MockHttpSession
        val otherDevice = api.post(sessionPath) {
            contentType = APPLICATION_JSON
            content = credentials
        }.andReturn().request.getSession(false) as MockHttpSession
        register(credentials.replace("Trader", "Other")).andExpect { status { isCreated() } }

        withdraw(owner).andExpect { status { isNoContent() } }
        assertThat(owner.isInvalid).isTrue()
        assertThat(jdbc.sql("SELECT login_id FROM members").query(String::class.java).list())
            .containsExactly("other")
        api.post(sessionPath) {
            contentType = APPLICATION_JSON
            content = credentials
        }.andExpect { status { isUnauthorized() } }

        val newOwner = register(credentials).andExpect { status { isCreated() } }
            .andReturn().request.getSession(false) as MockHttpSession
        api.get(sessionPath) { session = otherDevice }.andExpect { status { isNoContent() } }
        api.patch(nicknamePath) {
            session = otherDevice
            contentType = APPLICATION_JSON
            content = """{"nickname":"이전 계정"}"""
        }.andExpect { status { isUnauthorized() } }
        withdraw(otherDevice).andExpect { status { isUnauthorized() } }
        api.get(sessionPath) { session = newOwner }.andExpect { jsonPath("$.loginId") { value("trader") } }
    }

    private fun withdraw(signedIn: MockHttpSession?, password: String = "test password") =
        api.delete("/api/members/me") {
            signedIn?.let { session = it }
            contentType = APPLICATION_JSON
            content = """{"password":"$password"}"""
        }

    private fun register(body: String) = api.post("/api/members") {
        contentType = APPLICATION_JSON
        content = body
    }
}
