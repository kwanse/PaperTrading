package com.papertrading.member

import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType.APPLICATION_JSON_VALUE
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

private const val SESSION_LOGIN_ID = "member.loginId"

@RestController
@RequestMapping("/api/members")
class MemberController(private val members: MemberService) {
    @PostMapping(consumes = [APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun register(@RequestBody signup: SignupRequest, request: HttpServletRequest): MemberProfile =
        signIn(request, members.register(signup))

    @PostMapping("/session", consumes = [APPLICATION_JSON_VALUE])
    fun login(@RequestBody login: LoginRequest, request: HttpServletRequest): MemberProfile =
        signIn(request, members.authenticate(login))

    @GetMapping("/session")
    fun session(request: HttpServletRequest): ResponseEntity<MemberProfile> {
        val member = sessionLoginId(request)?.let(members::profile)
        val status = if (member == null) HttpStatus.NO_CONTENT else HttpStatus.OK
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(member)
    }

    @DeleteMapping("/session")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(request: HttpServletRequest) {
        request.getSession(false)?.invalidate()
    }

    @PatchMapping("/me/nickname", consumes = [APPLICATION_JSON_VALUE])
    fun updateNickname(@RequestBody change: NicknameRequest, request: HttpServletRequest): MemberProfile {
        val loginId = sessionLoginId(request) ?: throw loginRequired()
        return members.changeNickname(loginId, change.nickname)
    }

    @ExceptionHandler(ResponseStatusException::class)
    fun memberError(error: ResponseStatusException) =
        ResponseEntity.status(error.statusCode).body(mapOf("message" to error.reason))

    private fun signIn(request: HttpServletRequest, member: MemberProfile): MemberProfile {
        request.getSession(false)?.invalidate()
        request.getSession(true).setAttribute(SESSION_LOGIN_ID, member.loginId)
        return member
    }

    private fun sessionLoginId(request: HttpServletRequest) =
        request.getSession(false)?.getAttribute(SESSION_LOGIN_ID) as String?
}
