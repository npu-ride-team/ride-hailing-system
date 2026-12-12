package cn.npu.pricing;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import cn.npu.pricing.Fares.Document;
import cn.npu.pricing.Fares.Fee;

@RestController
class FareExplanationApi {
    private final Pricing pricing;
    private final Peers peers;

    FareExplanationApi(Pricing pricing, Peers peers) {
        this.pricing = pricing;
        this.peers = peers;
    }

    record Explanation(Document quote, Document bill, Fee change) {}

    @GetMapping("/api/pricing/orders/{orderId}/fare-explanation")
    Explanation explain(@PathVariable long orderId,
                        @RequestHeader(name = "Authorization", required = false) String authorization) {
        Document bill = pricing.visibleBill(orderId, peers.identity(authorization));
        // A settled bill can outlive its quote's booking window and the current price rule.
        Document quote = pricing.findQuote(bill.quoteId());
        Fee change = new Fee(bill.baseFen() - quote.baseFen(), bill.distanceFen() - quote.distanceFen(),
                bill.timeFen() - quote.timeFen(), bill.amountFen() - quote.amountFen());
        return new Explanation(quote, bill, change);
    }
}
