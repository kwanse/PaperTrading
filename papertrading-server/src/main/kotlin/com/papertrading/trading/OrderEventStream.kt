package com.papertrading.trading

import com.fasterxml.jackson.databind.ObjectMapper
import com.papertrading.member.requireMemberId
import com.papertrading.member.signedInMember
import jakarta.annotation.PreDestroy
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.servlet.http.HttpSession
import org.postgresql.PGConnection
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter
import java.io.IOException
import java.sql.SQLException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.TimeUnit
import javax.sql.DataSource

private const val REPLAY_LIMIT = 256
private data class OrderUpdate(val order: Receipt, val committedAt: Long?)
private data class StoredEvent(val id: Long, val receipt: Receipt)

private class LiveAccount(private val member: UUID) {
    val revision = AtomicLong()
    private var loadedRevision = -1L
    private var holdings: AccountHoldings? = null
    private var lastCheck = 0L
    private var latest: PortfolioView? = null
    var connections = 0

    @Synchronized fun value(portfolio: PaperPortfolio): PortfolioView {
        val current = revision.get()
        val now = System.nanoTime()
        if (current != loadedRevision) {
            holdings = portfolio.holdings(member)
            loadedRevision = current
        } else if (now - lastCheck < TimeUnit.MILLISECONDS.toNanos(500)) {
            latest?.let { return it }
        }
        val next = portfolio.evaluate(checkNotNull(holdings))
        val previous = latest
        if (previous == null || previous.copy(asOf = next.asOf) != next) latest = next
        lastCheck = now
        return checkNotNull(latest)
    }
}

private class Subscriber(val member: UUID, private val session: HttpSession, val account: LiveAccount) {
    val emitter = SseEmitter(0L)
    val wake = Semaphore(0)
    @Volatile var closed = false

    fun authorized() = !closed && try {
        session.signedInMember() == member
    } catch (_: IllegalStateException) {
        false // The session was invalidated by logout.
    }

    fun stop() {
        closed = true
        wake.release()
    }
}

@RestController
class OrderStreamController(private val streams: OrderEventStream) {
    @GetMapping("/api/trading/events", produces = ["text/event-stream"])
    fun events(request: HttpServletRequest, response: HttpServletResponse,
               @RequestHeader("Last-Event-ID", required = false) lastId: String?): SseEmitter {
        val member = request.requireMemberId()
        response.setHeader("Cache-Control", "no-store")
        response.setHeader("X-Accel-Buffering", "no")
        return streams.open(member, request.getSession(false), lastId?.toLongOrNull())
    }
}

@Component
class OrderEventStream(
    private val source: DataSource, private val jdbc: JdbcClient,
    private val mapper: ObjectMapper, private val ledger: OrderLedger, private val timings: OrderTimings,
    private val portfolio: PaperPortfolio,
) {
    private val logger = LoggerFactory.getLogger(javaClass)
    private val accounts = ConcurrentHashMap<UUID, LiveAccount>()
    private val clients = ConcurrentHashMap.newKeySet<Subscriber>()
    private val workers = Executors.newVirtualThreadPerTaskExecutor()

    @EventListener(ApplicationReadyEvent::class)
    fun listen() { workers.execute(::listenForCommits) }

    private fun listenForCommits() {
        while (!workers.isShutdown) {
            try {
                source.connection.use { connection ->
                    connection.createStatement().use { it.execute("LISTEN paper_order_commits") }
                    val postgres = connection.unwrap(PGConnection::class.java)
                    // Catch commits made while the listener was reconnecting.
                    accounts.values.forEach { it.revision.incrementAndGet() }
                    clients.forEach { it.wake.release() }
                    while (!workers.isShutdown) {
                        val members = postgres.getNotifications(1000)?.map { it.parameter }?.toSet().orEmpty()
                        if (members.isNotEmpty()) {
                            members.forEach { accounts[UUID.fromString(it)]?.revision?.incrementAndGet() }
                            clients.filter { it.member.toString() in members }.forEach { it.wake.release() }
                        }
                    }
                }
            } catch (failure: SQLException) {
                if (workers.isShutdown) return
                logger.warn("주문 커밋 알림 연결 재시도", failure)
                try {
                    Thread.sleep(1000)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return
                }
            }
        }
    }

    fun open(member: UUID, session: HttpSession, lastId: Long?): SseEmitter {
        val account = accounts.compute(member) { _, old ->
            (old ?: LiveAccount(member)).also { it.connections++ }
        }!!
        val client = Subscriber(member, session, account)
        client.emitter.onCompletion(client::stop)
        client.emitter.onError { client.stop() }
        client.emitter.onTimeout(client::stop)
        clients.add(client)
        workers.execute { serve(client, lastId) }
        return client.emitter
    }

    private fun serve(client: Subscriber, lastId: Long?) {
        try {
            if (!client.authorized()) return
            var cursor = if (lastId != null && known(client.member, lastId)) {
                client.emitter.send(SseEmitter.event().comment("connected"))
                lastId
            } else snapshot(client)
            var previous: PortfolioView? = null
            var lastHeartbeat = System.nanoTime()
            while (client.authorized()) {
                val events = after(client.member, cursor)
                if (events.size > REPLAY_LIMIT) {
                    cursor = snapshot(client)
                } else {
                    for (event in events) {
                        if (!client.authorized()) return
                        val update = OrderUpdate(event.receipt, timings.committedAt(client.member, event.receipt))
                        client.emitter.send(SseEmitter.event().id(event.id.toString()).name("order").data(update))
                        cursor = event.id
                    }
                }
                do {
                    if (!client.authorized()) return
                    val value = client.account.value(portfolio)
                    if (value !== previous && client.authorized()) {
                        client.emitter.send(SseEmitter.event().name("portfolio").data(value))
                        previous = value
                    }
                    if (System.nanoTime() - lastHeartbeat >= TimeUnit.SECONDS.toNanos(15)) {
                        client.emitter.send(SseEmitter.event().comment("heartbeat"))
                        lastHeartbeat = System.nanoTime()
                    }
                } while (!client.wake.tryAcquire(500, TimeUnit.MILLISECONDS))
                client.wake.drainPermits()
            }
        } catch (_: IOException) {
            // Browser disconnected. EventSource resumes from its last delivered event.
        } catch (failure: Exception) {
            if (!workers.isShutdown && !client.closed) logger.warn("회원 주문 스트림 종료", failure)
        } finally {
            clients.remove(client)
            accounts.computeIfPresent(client.member) { _, account ->
                account.connections--
                account.takeIf { it.connections > 0 }
            }
            client.emitter.complete()
        }
    }

    private fun known(member: UUID, id: Long) = id == 0L || jdbc.sql(
        "SELECT EXISTS(SELECT 1 FROM paper_order_events WHERE member_id = ? AND id = ?)"
    ).params(member, id).query(Boolean::class.java).single()

    private fun snapshot(client: Subscriber): Long {
        // Read the watermark first. A concurrent commit is included in the snapshot or replayed by version.
        val id = jdbc.sql("SELECT COALESCE(MAX(id), 0) FROM paper_order_events WHERE member_id = ?")
            .param(client.member).query(Long::class.java).single()
        val history = ledger.history(client.member)
        if (client.authorized()) client.emitter.send(SseEmitter.event().id(id.toString()).name("snapshot").data(history))
        return id
    }

    private fun after(member: UUID, cursor: Long) = jdbc.sql("""
        SELECT id, receipt FROM paper_order_events WHERE member_id = ? AND id > ? ORDER BY id LIMIT ?
    """.trimIndent()).params(member, cursor, REPLAY_LIMIT + 1).query { row, _ ->
        StoredEvent(row.getLong(1), mapper.readValue(row.getString(2), Receipt::class.java))
    }.list()

    @PreDestroy fun stop() {
        clients.forEach(Subscriber::stop)
        workers.shutdownNow()
    }
}
