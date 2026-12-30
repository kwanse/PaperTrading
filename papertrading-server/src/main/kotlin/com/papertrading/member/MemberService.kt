package com.papertrading.member

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException
import java.util.UUID

data class MemberProfile(val loginId: String, val nickname: String)
class AuthenticatedMember(val id: UUID, val profile: MemberProfile)
class MemberCredentials(val loginId: String, val password: String)
class NicknameRequest(val nickname: String)
class WithdrawalRequest(val password: String)
private class StoredMember(val member: AuthenticatedMember, val passwordHash: String)

private val nicknameAdjectives = listOf("차분한", "느긋한", "용감한", "활기찬", "다정한", "씩씩한", "명랑한", "신중한")
private val nicknameAnimals = listOf("수달", "여우", "고래", "펭귄", "다람쥐", "고양이", "거북이", "토끼")

private fun generateNickname() = "${nicknameAdjectives.random()} ${nicknameAnimals.random()}"

@Configuration
class MemberConfiguration {
    @Bean
    fun passwordEncoder(): PasswordEncoder = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8()
}

@Service
class MemberService(private val jdbc: JdbcClient, private val passwords: PasswordEncoder) {
    private val missingMemberHash = checkNotNull(passwords.encode("unused member credential"))

    fun register(request: MemberCredentials): AuthenticatedMember {
        require(request.loginId.isNotEmpty()) { "아이디를 입력해 주세요." }
        require(request.password.isNotEmpty()) { "비밀번호를 입력해 주세요." }
        val member = MemberProfile(request.loginId.lowercase(), generateNickname())
        val hash = checkNotNull(passwords.encode(request.password)) { "비밀번호 해시 생성 실패" }
        val id = jdbc.sql(
            """
            INSERT INTO members (login_id, password_hash, nickname) VALUES (?, ?, ?)
            ON CONFLICT ON CONSTRAINT members_login_id_unique DO NOTHING
            RETURNING member_id
            """.trimIndent()
        ).params(member.loginId, hash, member.nickname)
            .query(UUID::class.java)
            .optional()
            .orElseThrow { ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다.") }
        return AuthenticatedMember(id, member)
    }

    fun authenticate(request: MemberCredentials): AuthenticatedMember {
        if (request.loginId.isEmpty() || request.password.isEmpty()) throw invalidLogin()
        val stored = jdbc.sql("SELECT member_id, login_id, nickname, password_hash FROM members WHERE login_id = ?")
            .param(request.loginId.lowercase())
            .query { row, _ ->
                val profile = MemberProfile(row.getString("login_id"), row.getString("nickname"))
                val member = AuthenticatedMember(row.getObject("member_id", UUID::class.java), profile)
                StoredMember(member, row.getString("password_hash"))
            }.optional().orElse(null)
        val matches = passwords.matches(request.password, stored?.passwordHash ?: missingMemberHash)
        if (!matches || stored == null) throw invalidLogin()
        return stored.member
    }

    fun profile(memberId: UUID): MemberProfile? =
        jdbc.sql("SELECT login_id, nickname FROM members WHERE member_id = ?")
            .param(memberId)
            .query(MemberProfile::class.java)
            .optional()
            .orElse(null)

    fun changeNickname(memberId: UUID, nickname: String): MemberProfile =
        jdbc.sql("UPDATE members SET nickname = ? WHERE member_id = ? RETURNING login_id, nickname")
            .params(validNickname(nickname), memberId)
            .query(MemberProfile::class.java)
            .optional()
            .orElseThrow(::loginRequired)

    fun withdraw(memberId: UUID, password: String) {
        val hash = jdbc.sql("SELECT password_hash FROM members WHERE member_id = ?")
            .param(memberId)
            .query(String::class.java)
            .optional()
            .orElseThrow(::loginRequired)
        if (!passwords.matches(password, hash)) {
            throw ResponseStatusException(HttpStatus.FORBIDDEN, "현재 비밀번호를 확인해 주세요.")
        }
        val deleted = jdbc.sql("DELETE FROM members WHERE member_id = ? AND password_hash = ?")
            .params(memberId, hash)
            .update()
        if (deleted == 0) throw loginRequired()
    }

    private fun validNickname(input: String): String {
        val nickname = input.trim()
        require(nickname.length in 1..20 && nickname.none(Char::isISOControl)) {
            "닉네임은 제어 문자 없이 1~20자로 입력해 주세요."
        }
        return nickname
    }

    private fun invalidLogin() =
        ResponseStatusException(HttpStatus.UNAUTHORIZED, "아이디 또는 비밀번호를 확인해 주세요.")
}

internal fun loginRequired() = ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.")
