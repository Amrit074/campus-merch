package campus.merch;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Arrays;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:webhook;MODE=Oracle;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "campus.razorpay.webhook=fixture-secret"})
@AutoConfigureMockMvc
class PaymentWebhookTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    @Test void campusApprovalAndComboReachPickup() throws Exception {
        var buyer=login("student"); var external=login("external"); var seller=login("seller"); var coordinator=login("coordinator");
        String proposal=json.readTree(mvc.perform(multipart("/api/proposals").file(new MockMultipartFile("file","permission.pdf","application/pdf","%PDF-fixture".getBytes(StandardCharsets.UTF_8)))
                .param("event","circuit").param("title","Team merch").param("details","Consented fixture").param("kind","STUDENT_LED")
                .session(buyer).header("X-CSRF",buyer.getAttribute("csrf"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("id").asText();
        String approval="{\"approve\":true,\"note\":\"Permit DEMO-01 confirmed\"}";
        mvc.perform(command(external,"/api/proposals/"+proposal+"/decision",approval)).andExpect(status().isForbidden());
        mvc.perform(command(coordinator,"/api/proposals/"+proposal+"/decision",approval)).andExpect(status().isOk());
        mvc.perform(command(coordinator,"/api/proposals/"+proposal+"/seller","{\"seller\":\"seller\"}")).andExpect(status().isOk());
        String combo="{\"offer\":\"combo\",\"hoodieSize\":\"L\",\"shirtSize\":\"M\"}";
        mvc.perform(command(external,"/api/collections/circuit/orders",combo)).andExpect(status().isForbidden());
        String order=json.readTree(mvc.perform(command(buyer,"/api/collections/circuit/orders",combo)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).path("id").asText();
        String path="/api/orders/"+order;
        mvc.perform(command(seller,path+"/decision","{\"approve\":true}")).andExpect(status().isOk());
        mvc.perform(command(buyer,path+"/checkout","{}")).andExpect(status().isOk()).andExpect(jsonPath("$.demo").value(true));
        mvc.perform(command(buyer,path+"/simulate","{}")).andExpect(status().isOk());
        mvc.perform(command(buyer,path+"/simulate","{}")).andExpect(status().isConflict());
        mvc.perform(get(path).session(buyer)).andExpect(status().isOk()).andExpect(jsonPath("$.amount").value(114900)).andExpect(jsonPath("$.garments[0].size_code").value("L")).andExpect(jsonPath("$.garments[1].size_code").value("M"));
        mvc.perform(get("/api/collections/circuit/production").session(seller)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));
        mvc.perform(command(seller,path+"/fulfill","{}")).andExpect(status().isOk());
        mvc.perform(command(seller,path+"/fulfill","{}")).andExpect(status().isOk());
        mvc.perform(get(path).session(buyer)).andExpect(jsonPath("$.status").value("COLLECTED"));
    }

    @Test void storefrontAssetsAndTiming() throws Exception {
        mvc.perform(get("/index.html")).andExpect(status().isOk());
        mvc.perform(get("/media/combo.webp")).andExpect(status().isOk());
        mvc.perform(get("/api/qr/circuit")).andExpect(status().isOk());
        long[] samples=new long[60];
        for(int i=-5;i<samples.length;i++) {
            long begin=System.nanoTime();
            mvc.perform(get("/api/store/circuit")).andExpect(status().isOk()).andExpect(jsonPath("$.offers.length()").value(3));
            if(i>=0)samples[i]=System.nanoTime()-begin;
        }
        Arrays.sort(samples);
        System.out.printf("Warm in-process storefront HTTP, n=60: p50 %.1f ms, p95 %.1f ms%n",samples[29]/1_000_000d,samples[56]/1_000_000d);
    }

    private MockHttpSession login(String actor) throws Exception {
        return (MockHttpSession)mvc.perform(post("/api/login").contentType("application/json").content("{\"email\":\""+actor+"@demo.campus\",\"password\":\"CampusDemo!26\"}"))
            .andExpect(status().isOk()).andReturn().getRequest().getSession(false);
    }

    private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder command(MockHttpSession session,String path,String data) {
        return post(path).contentType("application/json").content(data).session(session).header("X-CSRF",session.getAttribute("csrf"));
    }

    @Test void confirmsTheCapturedAmountOnce() throws Exception {
        db.update("INSERT INTO cm_orders(id,collection_id,buyer,offer_id,title,amount,status,gateway_id,profile_id) VALUES('fixture','circuit','student','combo','Combo',114900,'AWAITING_PAYMENT','order_fixture','default')");
        String event="""
            {"event":"order.paid","payload":{"payment":{"entity":{"id":"pay_fixture","order_id":"order_fixture","amount":114900,"currency":"INR","status":"captured"}}}}
            """;
        mvc.perform(post("/api/webhooks/razorpay").header("X-Razorpay-Event-Id","evt_fixture").header("X-Razorpay-Signature","invalid").content(event)).andExpect(status().isUnauthorized());
        assertEquals("AWAITING_PAYMENT",db.queryForObject("SELECT status FROM cm_orders WHERE id='fixture'",String.class));
        for (int retry=0;retry<2;retry++) {
            mvc.perform(post("/api/webhooks/razorpay").header("X-Razorpay-Event-Id","evt_fixture").header("X-Razorpay-Signature",signature(event)).content(event)).andExpect(status().isOk());
        }
        assertEquals("PAID",db.queryForObject("SELECT status FROM cm_orders WHERE id='fixture'",String.class));
        assertEquals(1,db.queryForObject("SELECT COUNT(*) FROM cm_event_log WHERE order_id='fixture'",Integer.class));
    }

    private String signature(String body) throws Exception {
        Mac mac=Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec("fixture-secret".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }
}
