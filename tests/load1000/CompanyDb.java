import java.sql.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.List;

// Offline fixture and numeric checks. Never open another OA installation.
public final class CompanyDb {
    public static void main(String[] args) throws Exception {
        Path work=Path.of("").toAbsolutePath();
        if (!work.getFileName().toString().startsWith("oa1000_") || !Files.isRegularFile(work.resolve("fixture.test")))
            throw new IllegalStateException("Temporary test database only");
        String url="jdbc:h2:file:./.oa-data/oa;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;IFEXISTS=TRUE;WRITE_DELAY=0";
        boolean seed=args[0].equals("seed");
        try(Connection db=DriverManager.getConnection(url, "pilot", ""); Statement st=db.createStatement()) {
            db.setAutoCommit(false);
            try {
                if(seed) {
                    try(ResultSet rs=st.executeQuery("SELECT count(*) FROM oa_person")) {
                        rs.next();
                        if(rs.getInt(1)!=10) throw new IllegalStateException("Fresh pilot expected");
                    }
                }
                for(String line:Files.readAllLines(work.resolve(seed?"seed.sql":"checks.sql"),StandardCharsets.UTF_8)){
                    if(line.isBlank()) continue;
                    if(seed) st.executeUpdate(line);
                    else {
                        String[] pair=line.split("\t",2);
                        if(!pair[1].startsWith("SELECT "))throw new IllegalArgumentException();
                        try(ResultSet rs=st.executeQuery(pair[1])) {
                            if(!rs.next())throw new IllegalStateException(pair[0]);
                            long v=rs.getLong(1);
                            if(rs.wasNull()||rs.next())throw new IllegalStateException(pair[0]);
                            System.out.println(pair[0]+"="+v);
                        }
                    }
                }
                if(seed)db.commit();else db.rollback();
            }catch(Exception e){db.rollback();throw e;}
        }
    }
}
