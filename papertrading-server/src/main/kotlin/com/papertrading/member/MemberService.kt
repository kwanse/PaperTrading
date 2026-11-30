package com.papertrading.member

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.web.server.ResponseStatusException

data class MemberProfile(val loginId: String, val nickname: String)
class SignupRequest(val loginId: String, val password: String, val nickname: String? = null)
class LoginRequest(val loginId: String, val password: String)
class NicknameRequest(val nickname: String)
private class StoredMember(val profile: MemberProfile, val passwordHash: String)

@Configuration
class MemberConfiguration {
    @Bean
    fun passwordEncoder(): PasswordEncoder = Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8()
}

@Service
class MemberService(private val jdbc: JdbcClient, private val passwords: PasswordEncoder) {
    private val loginIdPattern = Regex("[A-Za-z0-9_]{1,20}")
    private val missingMemberHash = passwords.encode("unused member credential")

    fun register(request: SignupRequest): MemberProfile {
        val loginId = request.loginId.trim()
        require(loginIdPattern.matches(loginId)) { "아이디는 영문, 숫자, 밑줄로 1~20자까지 입력해 주세요." }
        require(request.password.length in 8..128 && request.password.isNotBlank()) {
            "비밀번호는 8~128자로 입력해 주세요."
        }
        val member = MemberProfile(loginId.lowercase(), validNickname(request.nickname ?: loginId))
        try {
            jdbc.sql("INSERT INTO members (login_id, password_hash, nickname) VALUES (?, ?, ?)")
                .params(member.loginId, passwords.encode(request.password), member.nickname)
                .update()
        } catch (duplicate: DuplicateKeyException) {
            throw ResponseStatusException(HttpStatus.CONFLICT, "이미 사용 중인 아이디입니다.", duplicate)
        }
        return member
    }

    fun authenticate(request: LoginRequest): MemberProfile {
        val loginId = request.loginId.trim()
        if (!loginIdPattern.matches(loginId) || request.password.length !in 8..128) throw invalidLogin()
        val stored = jdbc.sql("SELECT login_id, nickname, password_hash FROM members WHERE login_id = ?")
            .param(loginId.lowercase())
            .query { row, _ ->
                val member = MemberProfile(row.getString("login_id"), row.getString("nickname"))
                StoredMember(member, row.getString("password_hash"))
            }.optional().orElse(null)
        val matches = passwords.matches(request.password, stored?.passwordHash ?: missingMemberHash)
        if (!matches || stored == null) throw invalidLogin()
        return stored.profile
    }

    fun profile(loginId: String): MemberProfile? =
        jdbc.sql("SELECT nickname FROM members WHERE login_id = ?")
            .param(loginId)
            .query(String::class.java)
            .optional()
            .map { MemberProfile(loginId, it) }
            .orElse(null)

    fun changeNickname(loginId: String, nickname: String): MemberProfile {
        val member = MemberProfile(loginId, validNickname(nickname))
        val updated = jdbc.sql("UPDATE members SET nickname = ? WHERE login_id = ?")
            .params(member.nickname, loginId)
            .update()
        if (updated == 0) throw loginRequired()
        return member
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
