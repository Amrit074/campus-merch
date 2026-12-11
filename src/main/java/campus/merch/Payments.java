package campus.merch;

import static campus.merch.Shop.*;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestClient;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class Payments {
    private final Shop shop;
    private final JdbcTemplate db;
    private final PaymentLedger ledger;
    private final RestClient gateway;
    private final String key, webhook;
    Payments(Shop shop,JdbcTemplate db,PaymentLedger ledger,@Value("${campus.razorpay.key}") String key,
             @Value("${campus.razorpay.secret}") String secret,@Value("${campus.razorpay.webhook}") String webhook) {
        this.shop=shop; this.db=db; this.ledger=ledger; this.key=key; this.webhook=webhook;
        var http=new JdkClientHttpRequestFactory(java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build());
        http.setReadTimeout(Duration.ofSeconds(7));
        gateway=RestClient.builder().requestFactory(http).baseUrl("https://api.razorpay.com/v1").defaultHeaders(h->h.setBasicAuth(key,secret)).build();
    }
    @PostMapping("/orders/{id}/checkout") Map<String,Object> checkout(@PathVariable String id,HttpServletRequest req) {
        require(key.isBlank() || key.startsWith("rzp_test_"),HttpStatus.SERVICE_UNAVAILABLE,"This build requires a Razorpay Test Mode key.");
        var user=shop.auth(req); var order=ledger.claim(id,user,key.isBlank());
        if (key.isBlank()) return Map.of("demo",true);
        String gatewayId=field(order,"gateway_id");
        if (gatewayId.isBlank()) {
            try {
                var response=gateway.post().uri("/orders").body(Map.of("amount",order.get("amount"),"currency","INR","receipt",id,"partial_payment",false)).retrieve().body(JsonNode.class);
                gatewayId=response.path("id").asText();
                require(!gatewayId.isBlank(),HttpStatus.BAD_GATEWAY,"Gateway order unavailable.");
                db.update("UPDATE cm_orders SET gateway_id=? WHERE id=? AND gateway_id=?",gatewayId,id,"creating:"+id);
            } catch(org.springframework.web.client.RestClientResponseException failure) {
                if(failure.getStatusCode().is4xxClientError()) db.update("UPDATE cm_orders SET gateway_id=NULL WHERE id=? AND gateway_id=?",id,"creating:"+id);
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"The payment provider could not create checkout.");
            } catch(org.springframework.web.client.ResourceAccessException failure) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,"Checkout is awaiting gateway reconciliation.");
            }
        }
        return Map.of("demo",false,"key",key,"order_id",gatewayId,"amount",order.get("amount"),"currency","INR");
    }
    @PostMapping("/orders/{id}/simulate") void simulate(@PathVariable String id,HttpServletRequest req) {
        require(shop.demoEnabled() && key.isBlank(),HttpStatus.FORBIDDEN,"Simulation is disabled for configured gateways.");
        ledger.simulate(id,shop.auth(req));
    }
    @PostMapping("/webhooks/razorpay") void webhook(@RequestBody byte[] bytes,
           @RequestHeader("X-Razorpay-Signature") String signature,@RequestHeader("X-Razorpay-Event-Id") String event) throws Exception {
        require(!webhook.isBlank(),HttpStatus.SERVICE_UNAVAILABLE,"Configure the webhook secret.");
        Mac mac=Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(webhook.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        require(MessageDigest.isEqual(HexFormat.of().formatHex(mac.doFinal(bytes)).getBytes(StandardCharsets.US_ASCII),signature.getBytes(StandardCharsets.US_ASCII)),HttpStatus.UNAUTHORIZED,"Invalid gateway signature.");
        JsonNode json=new com.fasterxml.jackson.databind.ObjectMapper().readTree(bytes);
        if (!json.path("event").asText().equals("order.paid")) return;
        var pay=json.path("payload").path("payment").path("entity");
        require(pay.path("status").asText().equals("captured") && pay.path("currency").asText().equals("INR") && !pay.path("id").asText().isBlank() && !pay.path("order_id").asText().isBlank(),HttpStatus.BAD_REQUEST,"Unexpected payment data.");
        ledger.record(event,pay.path("order_id").asText(),pay.path("id").asText(),pay.path("amount").asInt());
    }
}

@Service
class PaymentLedger {
    private final Shop shop;
    private final JdbcTemplate db;
    PaymentLedger(Shop shop,JdbcTemplate db) { this.shop=shop; this.db=db; }
    @Transactional Map<String,Object> claim(String id,Map<String,Object> buyer,boolean offline) {
        var order=shop.order(id,true); shop.buyer(buyer,order); payable(order);
        require(field(shop.one("SELECT method FROM cm_profile WHERE id=?",order.get("profile_id")),"method").equals("GATEWAY"),HttpStatus.CONFLICT,"Use the approved transfer instructions for this order.");
        require(!offline || shop.demoEnabled(),HttpStatus.SERVICE_UNAVAILABLE,"Payment gateway is not configured.");
        if(!offline) {
            require(!field(order,"gateway_id").startsWith("creating:"),HttpStatus.CONFLICT,"Checkout creation is in progress or awaiting reconciliation.");
            if(order.get("gateway_id")==null) db.update("UPDATE cm_orders SET gateway_id=? WHERE id=?","creating:"+id,id);
        }
        return order;
    }
    @Transactional void simulate(String id,Map<String,Object> buyer) {
        var order=claim(id,buyer,true);
        db.update("UPDATE cm_orders SET status='PAID',payment_id=? WHERE id=?","sim-"+order.get("id"),id);
    }
    @Transactional void record(String event,String gateway,String payment,int amount) {
        var o=shop.one("SELECT * FROM cm_orders WHERE gateway_id=? FOR UPDATE",gateway);
        require(number(o,"amount")==amount,HttpStatus.BAD_REQUEST,"Payment amount does not match the order.");
        if (!shop.rows("SELECT id FROM cm_event_log WHERE id=?",event).isEmpty()) return;
        db.update("INSERT INTO cm_event_log(id,order_id) VALUES(?,?)",event,o.get("id"));
        if (field(o,"status").equals("EXPIRED")) db.update("UPDATE cm_orders SET status='REFUND_REVIEW',payment_id=? WHERE id=?",payment,o.get("id"));
        if (field(o,"status").equals("AWAITING_PAYMENT")) db.update("UPDATE cm_orders SET status='PAID',payment_id=? WHERE id=?",payment,o.get("id"));
    }
    @org.springframework.scheduling.annotation.Scheduled(initialDelay=30000,fixedDelay=30000)
    @Transactional public void expire() {
        for(var candidate:shop.rows("SELECT id FROM cm_orders WHERE status='AWAITING_PAYMENT' AND pay_by<? FETCH FIRST 50 ROWS ONLY",Timestamp.from(Instant.now()))) {
            var o=shop.order(field(candidate,"id"),true);
            if (!field(o,"status").equals("AWAITING_PAYMENT")) continue;
            for(var g:shop.rows("SELECT garment,size_code FROM cm_garment WHERE order_id=? ORDER BY garment",o.get("id")))
                db.update("UPDATE cm_stock SET available=available+1 WHERE collection_id=? AND garment=? AND size_code=?",o.get("collection_id"),g.get("garment"),g.get("size_code"));
            db.update("UPDATE cm_orders SET status='EXPIRED' WHERE id=?",o.get("id"));
        }
    }
}
