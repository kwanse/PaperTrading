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
import java.util.UUID

private const val SESSION_MEMBER_ID = "member.id"

@RestController
@RequestMapping("/api/members")
class MemberController(private val members: MemberService) {
    @PostMapping(consumes = [APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.CREATED)
    fun register(@RequestBody signup: MemberCredentials, request: HttpServletRequest): MemberProfile =
        signIn(request, members.register(signup))

    @PostMapping("/session", consumes = [APPLICATION_JSON_VALUE])
    fun login(@RequestBody login: MemberCredentials, request: HttpServletRequest): MemberProfile =
        signIn(request, members.authenticate(login))

    @GetMapping("/session")
    fun session(request: HttpServletRequest): ResponseEntity<MemberProfile> {
        val member = sessionMemberId(request)?.let(members::profile)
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
        val memberId = request.requireMemberId()
        return members.changeNickname(memberId, change.nickname)
    }

    @DeleteMapping("/me", consumes = [APPLICATION_JSON_VALUE])
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun withdraw(@RequestBody withdrawal: WithdrawalRequest, request: HttpServletRequest) {
        val memberId = request.requireMemberId()
        members.withdraw(memberId, withdrawal.password)
        logout(request)
    }

    @ExceptionHandler(ResponseStatusException::class)
    fun memberError(error: ResponseStatusException) =
        ResponseEntity.status(error.statusCode).body(mapOf("message" to error.reason))

    private fun signIn(request: HttpServletRequest, member: AuthenticatedMember): MemberProfile {
        request.getSession(false)?.invalidate()
        request.getSession(true).setAttribute(SESSION_MEMBER_ID, member.id)
        return member.profile
    }

}

internal fun jakarta.servlet.http.HttpSession.signedInMember() = getAttribute(SESSION_MEMBER_ID) as UUID?
private fun sessionMemberId(request: HttpServletRequest) = request.getSession(false)?.signedInMember()

internal fun HttpServletRequest.requireMemberId(): UUID = sessionMemberId(this) ?: throw loginRequired()
