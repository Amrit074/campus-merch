package campus.merch;

import java.util.List;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import javax.sql.DataSource;

@SpringBootApplication
@org.springframework.scheduling.annotation.EnableScheduling
public class Campus {
    public static void main(String[] args) { SpringApplication.run(Campus.class, args); }

    @Bean BCryptPasswordEncoder passwords() { return new BCryptPasswordEncoder(); }

    @Bean ApplicationRunner initializer(DataSource source, JdbcTemplate db, BCryptPasswordEncoder encoder,
                                        @org.springframework.beans.factory.annotation.Value("${campus.demo}") boolean demo) {
        return args -> {
            try { db.queryForObject("SELECT COUNT(*) FROM cm_event_log", Long.class); }
            catch (org.springframework.jdbc.BadSqlGrammarException missing) {
                new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
            }
            if (!demo || db.queryForObject("SELECT COUNT(*) FROM cm_college", Long.class) > 0) return;
            db.update("INSERT INTO cm_college VALUES('north','Northbridge Institute of Technology','DEMO-001',1)");
            db.update("INSERT INTO cm_college VALUES('south','Southbank Institute of Technology','DEMO-002',1)");
            String pass = encoder.encode("CampusDemo!26");
            for (String[] row : List.of(new String[]{"student","Aarav Mehta","north","STUDENT"}, new String[]{"external","Riya Shah","south","STUDENT"}, new String[]{"seller","Dev Patel","north","STUDENT"}, new String[]{"coordinator","Meera Rao","north","COORDINATOR"}, new String[]{"finance","Nisha Sen","north","FINANCE"}, new String[]{"admin","Anika Das","north","ADMIN"}, new String[]{"platform","Campus Operator","north","PLATFORM"},new String[]{"pending","Ishaan Roy","north","STUDENT"})) {
                db.update("INSERT INTO cm_user VALUES(?,?,?,?,?,?,?)",row[0], row[0]+"@demo.campus",row[1],pass,row[2],row[3],row[0].equals("pending")?0:1);
            }
            db.update("INSERT INTO cm_event VALUES('circuit','north','Circuit Tech Fest','coordinator')");
            db.update("INSERT INTO cm_proposal(id,event_id,author,title,details,kind,status,reviewer) VALUES('launch','circuit','seller','Circuit ’26 Collection','Official fest apparel','OFFICIAL','APPROVED','coordinator')");
            db.update("INSERT INTO cm_collection(id,proposal_id,seller,published) VALUES('circuit','launch','seller',1)");
            db.update("INSERT INTO cm_profile(id,collection_id,method,payee,destination,status,reviewer) VALUES('default','circuit','GATEWAY','Circuit Organising Committee','Test merchant','APPROVED','finance')");
            db.update("UPDATE cm_collection SET profile_id='default' WHERE id='circuit'");
            db.update("INSERT INTO cm_offer VALUES('hoodie','circuit','Circuit Hoodie','Heavyweight fleece with a circuit-print chest graphic.','hoodie',89900,0,1)");
            db.update("INSERT INTO cm_offer VALUES('shirt','circuit','Circuit T-shirt','Soft cotton with the official fest circuit artwork.','shirt',39900,1,0)");
            db.update("INSERT INTO cm_offer VALUES('combo','circuit','Hoodie + T-shirt','Both fest essentials. Choose each size independently.','combo',114900,1,1)");
            stock(db,"circuit");
        };
    }

    static void stock(JdbcTemplate db,String collection) {
        for (String garment : List.of("shirt","hoodie"))
            for (String size : List.of("S","M","L","XL","XXL"))
                db.update("INSERT INTO cm_stock VALUES(?,?,?,?)",collection,garment,size,100);
    }
}
