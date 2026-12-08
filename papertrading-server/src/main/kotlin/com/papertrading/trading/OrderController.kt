package com.papertrading.trading

import com.papertrading.member.requireMemberId
import jakarta.servlet.http.HttpServletRequest
import java.util.UUID
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType.APPLICATION_JSON_VALUE
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.*

data class OrderAcknowledgment(val requestId: UUID)

@RestController
@RequestMapping("/api/trading")
class OrderController(private val orders: PaperOrders, private val quotes: TradingQuotes) {
    @PostMapping("/preview", consumes = [APPLICATION_JSON_VALUE])
    fun preview(@RequestBody terms: OrderTerms, request: HttpServletRequest): QuoteView {
        request.requireMemberId()
        return quotes.capture(terms).view()
    }

    @PostMapping("/orders", consumes = [APPLICATION_JSON_VALUE])
    fun submit(@RequestBody order: OrderRequest, request: HttpServletRequest): ResponseEntity<*> {
        val receipt = orders.submit(request.requireMemberId(), order)
        if (receipt.status == OrderStatus.REJECTED)
            return ResponseEntity.unprocessableEntity().body(mapOf("message" to receipt.message))
        return ResponseEntity.accepted().body(OrderAcknowledgment(receipt.requestId))
    }

    @GetMapping("/orders/{id}")
    fun result(@PathVariable id: UUID, request: HttpServletRequest) =
        orders.result(request.requireMemberId(), id)

    @DeleteMapping("/orders/{id}")
    fun cancel(@PathVariable id: UUID, request: HttpServletRequest) =
        OrderAcknowledgment(orders.cancel(request.requireMemberId(), id).requestId)

    @GetMapping("/orders")
    fun history(request: HttpServletRequest) = orders.history(request.requireMemberId())

    @ExceptionHandler(IllegalArgumentException::class)
    fun invalid(error: IllegalArgumentException) =
        ResponseEntity.badRequest().body(mapOf("message" to error.message))

    @ExceptionHandler(QuoteUnavailable::class)
    fun unavailable(error: QuoteUnavailable) =
        ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(mapOf("message" to error.message))
}
