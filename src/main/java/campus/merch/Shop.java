package campus.merch;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class Shop {
    final JdbcTemplate db;
    final BCryptPasswordEncoder passwords;
    final boolean demo;
    Shop(JdbcTemplate db, BCryptPasswordEncoder passwords, @Value("${campus.demo}") boolean demo) {
        this.db=db; this.passwords=passwords; this.demo=demo;
    }
    boolean demoEnabled() { return demo; }
    static String id() { return UUID.randomUUID().toString(); }
    static void require(boolean ok, HttpStatus status, String message) {
        if (!ok) throw new ResponseStatusException(status,message);
    }
    static String field(Map<String,?> row,String name) { return Objects.toString(row.get(name),""); }
    static int number(Map<String,?> row,String name) { return ((Number)row.get(name)).intValue(); }
    static String input(Map<String,?> row,String key,int max,boolean required) {
        String value=field(row,key).trim();
        require(value.length()<=max && (!required || !value.isBlank()),HttpStatus.BAD_REQUEST,"Check the "+key+" field.");
        return value;
    }
    List<Map<String,Object>> rows(String sql,Object... params) {
        return db.queryForList(sql,params).stream().map(row -> {
            Map<String,Object> keys=new LinkedHashMap<>();
            row.forEach((key,value)->keys.put(key.toLowerCase(Locale.ROOT),value));
            return keys;
        }).toList();
    }
    Map<String,Object> one(String sql,Object... params) {
        var result=rows(sql,params);
        require(!result.isEmpty(),HttpStatus.NOT_FOUND,"This record is unavailable.");
        return result.get(0);
    }
    Map<String,Object> auth(HttpServletRequest req) {
        HttpSession session=req.getSession(false);
        require(session!=null && session.getAttribute("user")!=null,HttpStatus.UNAUTHORIZED,"Sign in to continue.");
        if (!Set.of("GET","HEAD").contains(req.getMethod()))
            require(Objects.equals(session.getAttribute("csrf"),req.getHeader("X-CSRF")),HttpStatus.FORBIDDEN,"Refresh the page and try again.");
        return one("SELECT u.id,u.name,u.role,u.college_id FROM cm_user u JOIN cm_college c ON c.id=u.college_id WHERE u.id=? AND u.active=1 AND c.verified=1",session.getAttribute("user"));
    }
    void role(Map<String,?> user,String role) {
        require(role.equals(field(user,"role")),HttpStatus.FORBIDDEN,"This action requires "+role.toLowerCase(Locale.ROOT)+" access.");
    }
    void campus(Map<String,?> user,Map<String,?> record) {
        require(field(user,"college_id").equals(field(record,"college_id")),HttpStatus.FORBIDDEN,"This action is limited to your college.");
    }
    void seller(Map<String,?> user,Map<String,?> collection) {
        campus(user,collection);
        require(field(user,"id").equals(field(collection,"seller")),HttpStatus.FORBIDDEN,"Only the appointed seller can do this.");
    }
    Map<String,Object> collection(String id) {
        return one("SELECT c.*,p.status AS approval,e.college_id,e.title AS event_title,k.name AS college_name FROM cm_collection c JOIN cm_proposal p ON p.id=c.proposal_id JOIN cm_event e ON e.id=p.event_id JOIN cm_college k ON k.id=e.college_id WHERE c.id=? AND k.verified=1",id);
    }
    Map<String,Object> order(String id,boolean lock) {
        return one("SELECT * FROM cm_orders WHERE id=?"+(lock?" FOR UPDATE":""),id);
    }
    void buyer(Map<String,?> user,Map<String,?> order) {
        campus(user,collection(field(order,"collection_id")));
        require(field(user,"id").equals(field(order,"buyer")),HttpStatus.FORBIDDEN,"This order belongs to another buyer.");
    }

    @PostMapping(value="/login",consumes="application/json") Map<String,Object> login(@RequestBody Map<String,String> input,HttpServletRequest req) {
        var users=rows("SELECT * FROM cm_user WHERE email=?",field(input,"email").trim().toLowerCase(Locale.ROOT));
        String password=field(input,"password");
        require(!users.isEmpty() && password.length()<=72 && passwords.matches(password,field(users.get(0),"pass")),HttpStatus.UNAUTHORIZED,"Check your email and password.");
        var user=users.get(0);
        require(number(user,"active")==1,HttpStatus.FORBIDDEN,"Your college membership is awaiting verification.");
        var session=req.getSession(); req.changeSessionId(); session.setAttribute("user",user.get("id")); session.setAttribute("csrf",id());
        return session(req,user);
    }
    Map<String,Object> session(HttpServletRequest req,Map<String,Object> user) {
        return Map.of("id",user.get("id"),"name",user.get("name"),"role",user.get("role"),"college",user.get("college_id"),"csrf",req.getSession().getAttribute("csrf"));
    }
    @GetMapping("/session") Map<String,Object> current(HttpServletRequest req) { return session(req,auth(req)); }
    @PostMapping("/logout") void logout(HttpServletRequest req) { auth(req); req.getSession().invalidate(); }

    @GetMapping("/store/{id}") ResponseEntity<Map<String,Object>> store(@PathVariable String id) {
        var store=collection(id);
        require(number(store,"published")==1,HttpStatus.NOT_FOUND,"This collection is still private.");
        var products=rows("SELECT id,title,description,art,price,shirt_qty,hoodie_qty FROM cm_offer WHERE collection_id=? ORDER BY CASE art WHEN 'hoodie' THEN 1 WHEN 'shirt' THEN 2 ELSE 3 END,id",id);
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(java.time.Duration.ofSeconds(15)).cachePublic())
            .body(Map.of("id",id,"event",store.get("event_title"),"college",store.get("college_name"),"offers",products));
    }
    @GetMapping("/qr/{id}") ResponseEntity<byte[]> qr(@PathVariable String id,
            @Value("${campus.origin}") String configured,HttpServletRequest req) throws Exception {
        require(number(collection(id),"published")==1,HttpStatus.NOT_FOUND,"This collection is still private.");
        String origin=configured.isBlank()?req.getScheme()+"://"+req.getServerName()+":"+req.getServerPort():configured;
        var data=new com.google.zxing.qrcode.QRCodeWriter().encode(origin+"/store/"+id,com.google.zxing.BarcodeFormat.QR_CODE,280,280);
        var out=new java.io.ByteArrayOutputStream();
        com.google.zxing.client.j2se.MatrixToImageWriter.writeToStream(data,"PNG",out);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(out.toByteArray());
    }

    @GetMapping("/workspace") Map<String,Object> workspace(HttpServletRequest req) {
        var u=auth(req); Object college=u.get("college_id"), actor=u.get("id"); String role=field(u,"role");
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("events",rows("SELECT id,title FROM cm_event WHERE college_id=? ORDER BY title",college));
        String proposals="SELECT p.id,p.title,p.details,p.kind,p.status,p.review_note,p.event_id,p.author,CASE WHEN p.document_data IS NULL THEN 0 ELSE 1 END AS attachment,c.id AS collection_id,c.published,c.seller FROM cm_proposal p JOIN cm_event e ON e.id=p.event_id LEFT JOIN cm_collection c ON c.proposal_id=p.id WHERE e.college_id=?";
        result.put("proposals",role.equals("COORDINATOR")?rows(proposals+" AND e.coordinator=? ORDER BY p.title",college,actor):rows(proposals+" AND p.author=? ORDER BY p.title",college,actor));
        result.put("collections",rows("SELECT c.id,p.title,c.published,c.profile_id FROM cm_collection c JOIN cm_proposal p ON p.id=c.proposal_id WHERE c.seller=? ORDER BY p.title",actor));
        if (Set.of("COORDINATOR","ADMIN").contains(role)) result.put("members",rows("SELECT id,name,role,active FROM cm_user WHERE college_id=? ORDER BY name",college));
        if (role.equals("PLATFORM")) result.put("colleges",rows("SELECT * FROM cm_college ORDER BY name"));
        if (role.equals("FINANCE")) {
            result.put("profiles",rows("SELECT f.id,f.collection_id,f.method,f.payee,f.destination,f.status,CASE WHEN f.qr_data IS NULL THEN 0 ELSE 1 END AS has_qr FROM cm_profile f JOIN cm_collection c ON c.id=f.collection_id JOIN cm_proposal p ON p.id=c.proposal_id JOIN cm_event e ON e.id=p.event_id WHERE e.college_id=? ORDER BY f.status,f.payee",college));
            result.put("transfers",rows("SELECT o.id,o.title,o.amount,o.transfer_ref FROM cm_orders o JOIN cm_collection c ON c.id=o.collection_id JOIN cm_proposal p ON p.id=c.proposal_id JOIN cm_event e ON e.id=p.event_id WHERE e.college_id=? AND o.status='REVIEW'",college));
        }
        return result;
    }
    @PostMapping("/colleges/{id}/verify") void verifyCollege(@PathVariable String id,HttpServletRequest req) {
        role(auth(req),"PLATFORM"); db.update("UPDATE cm_college SET verified=1 WHERE id=?",id);
    }
    @PostMapping("/members/{id}/decision") void member(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var u=auth(req); role(u,"ADMIN"); var member=one("SELECT college_id,role FROM cm_user WHERE id=?",id); campus(u,member);
        require(field(member,"role").equals("STUDENT"),HttpStatus.BAD_REQUEST,"Only student memberships are editable here.");
        db.update("UPDATE cm_user SET active=? WHERE id=?",Boolean.TRUE.equals(body.get("approve"))?1:0,id);
    }
    @PostMapping("/events") void createEvent(@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var u=auth(req); role(u,"ADMIN"); String coordinator=input(body,"coordinator",40,true);
        var owner=one("SELECT * FROM cm_user WHERE id=? AND active=1",coordinator); campus(u,owner); role(owner,"COORDINATOR");
        db.update("INSERT INTO cm_event VALUES(?,?,?,?)",id(),u.get("college_id"),input(body,"title",120,true),coordinator);
    }
    @PostMapping(value="/proposals",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) Map<String,String> submit(@RequestParam String event,@RequestParam String title,
            @RequestParam String details,@RequestParam String kind,@RequestParam(required=false) MultipartFile file,HttpServletRequest req) throws IOException {
        var u=auth(req); campus(u,one("SELECT * FROM cm_event WHERE id=?",event));
        require(Set.of("OFFICIAL","STUDENT_LED").contains(kind),HttpStatus.BAD_REQUEST,"Choose a proposal type.");
        byte[] document=file==null || file.isEmpty()?null:file.getBytes();
        require(document!=null || !kind.equals("STUDENT_LED"),HttpStatus.BAD_REQUEST,"Upload the college permission PDF.");
        require(document==null || (document.length>5 && new String(document,0,5,java.nio.charset.StandardCharsets.US_ASCII).equals("%PDF-")),HttpStatus.BAD_REQUEST,"Permission documents must be PDFs.");
        String id=id();
        db.update("INSERT INTO cm_proposal(id,event_id,author,title,details,kind,document_data,status) VALUES(?,?,?,?,?,?,?,'PENDING')",id,event,u.get("id"),input(Map.of("title",title),"title",100,true),input(Map.of("details",details),"details",1000,true),kind,document);
        return Map.of("id",id);
    }
    Map<String,Object> proposal(String id) {
        return one("SELECT p.id,p.author,p.kind,p.status,e.coordinator,e.college_id FROM cm_proposal p JOIN cm_event e ON e.id=p.event_id WHERE p.id=?",id);
    }
    void reviewer(Map<String,Object> u,Map<String,Object> p) {
        campus(u,p); require(field(u,"id").equals(field(p,"coordinator")),HttpStatus.FORBIDDEN,"Only this event’s reviewer can do this.");
    }
    @GetMapping("/proposals/{id}/document") ResponseEntity<byte[]> document(@PathVariable String id,HttpServletRequest req) {
        var u=auth(req); var p=proposal(id); campus(u,p);
        if (!field(u,"id").equals(field(p,"author"))) reviewer(u,p);
        byte[] bytes=db.queryForObject("SELECT document_data FROM cm_proposal WHERE id=?",byte[].class,id);
        require(bytes!=null,HttpStatus.NOT_FOUND,"No permission document attached.");
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).header("Content-Disposition","attachment; filename=permission.pdf").body(bytes);
    }
    @PostMapping("/proposals/{id}/decision") void review(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var u=auth(req); var p=proposal(id); reviewer(u,p);
        boolean approve=Boolean.TRUE.equals(body.get("approve")); String note=input(body,"note",300,!approve || field(p,"kind").equals("STUDENT_LED"));
        require(db.update("UPDATE cm_proposal SET status=?,reviewer=?,review_note=? WHERE id=? AND status='PENDING'",approve?"APPROVED":"REJECTED",u.get("id"),note,id)==1,HttpStatus.CONFLICT,"This proposal was already reviewed.");
    }
    @PostMapping("/proposals/{id}/seller") @Transactional Map<String,String> assign(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var u=auth(req); var p=proposal(id); reviewer(u,p);
        require(field(p,"status").equals("APPROVED"),HttpStatus.CONFLICT,"Approve the proposal first.");
        String seller=input(body,"seller",40,true); campus(u,one("SELECT * FROM cm_user WHERE id=? AND active=1",seller));
        one("SELECT id FROM cm_proposal WHERE id=? FOR UPDATE",id);
        var existing=rows("SELECT id FROM cm_collection WHERE proposal_id=?",id);
        if (!existing.isEmpty()) { String c=field(existing.get(0),"id"); db.update("UPDATE cm_collection SET seller=? WHERE id=?",seller,c); return Map.of("id",c); }
        String c=id(); db.update("INSERT INTO cm_collection(id,proposal_id,seller,published) VALUES(?,?,?,0)",c,id,seller); Campus.stock(db,c); return Map.of("id",c);
    }
    @GetMapping("/collections/{id}/manage") Map<String,Object> manage(@PathVariable String id,HttpServletRequest req) {
        var u=auth(req); var c=collection(id); seller(u,c);
        return Map.of("offers",rows("SELECT * FROM cm_offer WHERE collection_id=? ORDER BY art",id),"orders",rows("SELECT id,title,amount,status,created_at FROM cm_orders WHERE collection_id=? ORDER BY created_at DESC FETCH FIRST 80 ROWS ONLY",id),"profiles",rows("SELECT id,method,payee,status FROM cm_profile WHERE collection_id=? ORDER BY status",id));
    }
    @PostMapping("/collections/{id}/offers") @Transactional void offer(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        seller(auth(req),collection(id)); String type=input(body,"art",15,true);
        require(Set.of("hoodie","shirt","combo").contains(type),HttpStatus.BAD_REQUEST,"Choose a merchandise type.");
        Object raw=body.get("price"); require(raw instanceof Integer && (int)raw>0 && (int)raw<=1000000,HttpStatus.BAD_REQUEST,"Enter a valid price.");
        String title=input(body,"title",100,true), description=input(body,"description",250,true);
        if (db.update("UPDATE cm_offer SET price=?,title=?,description=? WHERE collection_id=? AND art=?",raw,title,description,id,type)==0)
            db.update("INSERT INTO cm_offer VALUES(?,?,?,?,?,?,?,?)",id(),id,title,description,type,raw,type.equals("hoodie")?0:1,type.equals("shirt")?0:1);
    }
    @PostMapping("/collections/{id}/publish") void publish(@PathVariable String id,HttpServletRequest req) {
        var c=collection(id); seller(auth(req),c);
        require(c.get("profile_id")!=null && db.queryForObject("SELECT COUNT(*) FROM cm_offer WHERE collection_id=?",Long.class,id)>0,HttpStatus.CONFLICT,"Add an offer and get a payment profile approved first.");
        db.update("UPDATE cm_collection SET published=1 WHERE id=?",id);
    }
    @PostMapping(value="/collections/{id}/profiles",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) void profile(@PathVariable String id,@RequestParam String method,@RequestParam String payee,@RequestParam String destination,@RequestParam(required=false) MultipartFile qr,HttpServletRequest req) throws IOException {
        seller(auth(req),collection(id));
        require(Set.of("GATEWAY","UPI","BANK","QR").contains(method),HttpStatus.BAD_REQUEST,"Choose a payment method.");
        require(demo || method.equals("GATEWAY"),HttpStatus.FORBIDDEN,"Direct transfers are demo-only.");
        byte[] image=null;
        if (method.equals("QR")) {
            require(qr!=null && !qr.isEmpty(),HttpStatus.BAD_REQUEST,"Upload a UPI QR image.");
            try {
                var original=javax.imageio.ImageIO.read(qr.getInputStream());
                require(original!=null && (long)original.getWidth()*original.getHeight()<=4_000_000,HttpStatus.BAD_REQUEST,"Upload a smaller QR image.");
                var bits=new com.google.zxing.BinaryBitmap(new com.google.zxing.common.HybridBinarizer(new com.google.zxing.client.j2se.BufferedImageLuminanceSource(original)));
                String value=new com.google.zxing.MultiFormatReader().decode(bits).getText();
                var uri=java.net.URI.create(value);
                require("upi".equalsIgnoreCase(uri.getScheme()) && "pay".equalsIgnoreCase(uri.getHost()),HttpStatus.BAD_REQUEST,"The QR must contain a UPI payment destination.");
                destination=Arrays.stream(uri.getRawQuery().split("&")).filter(part->part.startsWith("pa=")).findFirst().map(part->java.net.URLDecoder.decode(part.substring(3),java.nio.charset.StandardCharsets.UTF_8)).orElse("");
                var out=new java.io.ByteArrayOutputStream();
                var clean=new com.google.zxing.qrcode.QRCodeWriter().encode("upi://pay?pa="+java.net.URLEncoder.encode(destination,java.nio.charset.StandardCharsets.UTF_8),com.google.zxing.BarcodeFormat.QR_CODE,280,280);
                com.google.zxing.client.j2se.MatrixToImageWriter.writeToStream(clean,"PNG",out); image=out.toByteArray();
            } catch (com.google.zxing.ReaderException | com.google.zxing.WriterException | IllegalArgumentException | NullPointerException bad) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"Could not read a UPI payment address from that image.");
            }
        }
        if (Set.of("UPI","QR").contains(method)) require(destination.matches("[a-zA-Z0-9._-]+@[a-zA-Z0-9.-]+"),HttpStatus.BAD_REQUEST,"Enter a valid UPI address.");
        db.update("INSERT INTO cm_profile(id,collection_id,method,payee,destination,qr_data,status) VALUES(?,?,?,?,?,?,'PENDING')",id(),id,method,input(Map.of("payee",payee),"payee",100,true),input(Map.of("destination",destination),"destination",140,true),image);
    }
    @PostMapping("/profiles/{id}/decision") @Transactional void approveProfile(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var u=auth(req); role(u,"FINANCE"); var p=one("SELECT * FROM cm_profile WHERE id=? FOR UPDATE",id); String c=field(p,"collection_id"); campus(u,collection(c));
        boolean approve=Boolean.TRUE.equals(body.get("approve"));
        require(db.update("UPDATE cm_profile SET status=?,reviewer=? WHERE id=? AND status='PENDING'",approve?"APPROVED":"REJECTED",u.get("id"),id)==1,HttpStatus.CONFLICT,"This profile was already reviewed.");
        if (approve) db.update("UPDATE cm_collection SET profile_id=? WHERE id=?",id,c);
    }

    @PostMapping("/collections/{id}/orders") @Transactional Map<String,String> place(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var u=auth(req); role(u,"STUDENT"); var c=collection(id); campus(u,c);
        require(number(c,"published")==1,HttpStatus.CONFLICT,"This collection is unavailable.");
        var offer=one("SELECT * FROM cm_offer WHERE id=? AND collection_id=?",input(body,"offer",40,true),id);
        Map<String,String> sizes=new LinkedHashMap<>(), names=new LinkedHashMap<>(); int amount=number(offer,"price");
        for(String garment:List.of("hoodie","shirt")) if(number(offer,garment+"_qty")==1) {
            String size=input(body,garment+"Size",4,true), name=input(body,garment+"Name",30,false);
            require(Set.of("S","M","L","XL","XXL").contains(size),HttpStatus.BAD_REQUEST,"Choose a size for each garment.");
            sizes.put(garment,size); names.put(garment,name); if(!name.isBlank()) amount+=4900;
        }
        String order=id(); db.update("INSERT INTO cm_orders(id,collection_id,buyer,offer_id,title,amount,status) VALUES(?,?,?,?,?,?,'REQUESTED')",order,id,u.get("id"),offer.get("id"),offer.get("title"),amount);
        sizes.forEach((key,value)->db.update("INSERT INTO cm_garment VALUES(?,?,?,?)",order,key,value,names.get(key)));
        return Map.of("id",order);
    }
    @GetMapping("/orders") List<Map<String,Object>> mine(HttpServletRequest req) {
        return rows("SELECT id,title,amount,status,created_at FROM cm_orders WHERE buyer=? ORDER BY created_at DESC FETCH FIRST 80 ROWS ONLY",auth(req).get("id"));
    }
    @GetMapping("/orders/{id}") Map<String,Object> detail(@PathVariable String id,HttpServletRequest req) {
        var o=order(id,false); buyer(auth(req),o);
        Map<String,Object> result=new LinkedHashMap<>(); for(String key:List.of("id","title","amount","status","pay_by")) result.put(key,o.get(key));
        result.put("garments",rows("SELECT garment,size_code,print_name FROM cm_garment WHERE order_id=? ORDER BY garment",id));
        if(o.get("profile_id")!=null) result.put("payment",one("SELECT method,payee,destination FROM cm_profile WHERE id=?",o.get("profile_id")));
        return result;
    }
    @GetMapping("/orders/{id}/qr") ResponseEntity<byte[]> paymentQr(@PathVariable String id,HttpServletRequest req) {
        var o=order(id,false); buyer(auth(req),o);
        require(o.get("profile_id")!=null,HttpStatus.NOT_FOUND,"No payment profile.");
        byte[] bytes=db.queryForObject("SELECT qr_data FROM cm_profile WHERE id=?",byte[].class,o.get("profile_id"));
        require(bytes!=null,HttpStatus.NOT_FOUND,"No payment QR.");
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore()).body(bytes);
    }
    @PostMapping("/orders/{id}/decision") @Transactional void decide(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var o=order(id,true); var c=collection(field(o,"collection_id")); seller(auth(req),c);
        require(field(o,"status").equals("REQUESTED"),HttpStatus.CONFLICT,"This order has already been reviewed.");
        if (!Boolean.TRUE.equals(body.get("approve"))) { db.update("UPDATE cm_orders SET status='REJECTED' WHERE id=?",id); return; }
        require(c.get("profile_id")!=null,HttpStatus.CONFLICT,"An approved payment profile is required.");
        for(var row:rows("SELECT garment,size_code FROM cm_garment WHERE order_id=? ORDER BY garment",id))
            require(db.update("UPDATE cm_stock SET available=available-1 WHERE collection_id=? AND garment=? AND size_code=? AND available>0",o.get("collection_id"),row.get("garment"),row.get("size_code"))==1,HttpStatus.CONFLICT,"A selected size is sold out.");
        db.update("UPDATE cm_orders SET status='AWAITING_PAYMENT',profile_id=?,pay_by=? WHERE id=?",c.get("profile_id"),Timestamp.from(Instant.now().plusSeconds(86400)),id);
    }
    @PostMapping("/orders/{id}/transfer") @Transactional void transfer(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var o=order(id,true); buyer(auth(req),o); payable(o);
        require(demo && !field(one("SELECT method FROM cm_profile WHERE id=?",o.get("profile_id")),"method").equals("GATEWAY"),HttpStatus.CONFLICT,"This order uses gateway checkout.");
        String ref=input(body,"reference",80,true).toUpperCase(Locale.ROOT);
        require(ref.matches("[A-Z0-9-]{6,80}"),HttpStatus.BAD_REQUEST,"Enter a valid transaction reference.");
        try { db.update("UPDATE cm_orders SET status='REVIEW',transfer_ref=? WHERE id=?",ref,id); }
        catch(org.springframework.dao.DuplicateKeyException e) { throw new ResponseStatusException(HttpStatus.CONFLICT,"That reference is already in use."); }
    }
    @PostMapping("/orders/{id}/confirm") @Transactional void confirm(@PathVariable String id,@RequestBody Map<String,Object> body,HttpServletRequest req) {
        var u=auth(req); role(u,"FINANCE"); var o=order(id,true); campus(u,collection(field(o,"collection_id")));
        require(demo && field(o,"status").equals("REVIEW"),HttpStatus.CONFLICT,"There is no transfer awaiting review.");
        boolean accept=Boolean.TRUE.equals(body.get("approve"));
        if(accept) db.update("UPDATE cm_orders SET status='PAID' WHERE id=?",id);
        else db.update("UPDATE cm_orders SET status='AWAITING_PAYMENT',transfer_ref=NULL WHERE id=?",id);
    }
    @PostMapping("/orders/{id}/fulfill") @Transactional void fulfill(@PathVariable String id,HttpServletRequest req) {
        var o=order(id,true); seller(auth(req),collection(field(o,"collection_id"))); String state=field(o,"status");
        require(Set.of("PAID","READY").contains(state),HttpStatus.CONFLICT,"This order is not ready for this action.");
        db.update("UPDATE cm_orders SET status=? WHERE id=?",state.equals("PAID")?"READY":"COLLECTED",id);
    }
    @GetMapping("/collections/{id}/production") List<Map<String,Object>> production(@PathVariable String id,HttpServletRequest req) {
        seller(auth(req),collection(id));
        return rows("SELECT g.garment,g.size_code,g.print_name,COUNT(*) AS quantity FROM cm_garment g JOIN cm_orders o ON o.id=g.order_id WHERE o.collection_id=? AND o.status IN ('PAID','READY','COLLECTED') GROUP BY g.garment,g.size_code,g.print_name ORDER BY g.garment,g.size_code",id);
    }
    static void payable(Map<String,Object> o) {
        require(field(o,"status").equals("AWAITING_PAYMENT") && o.get("pay_by") instanceof Timestamp t && t.toInstant().isAfter(Instant.now()),HttpStatus.CONFLICT,"This order is no longer awaiting payment.");
    }
}
