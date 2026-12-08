package RuyiBang.ottPlatform.starcloset;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;

/** Bounded, idempotent initial copy. Does not delete or change approval of existing images. */
@Component
public class StarClosetImageBackfill implements ApplicationRunner {
    private static final Logger log=LoggerFactory.getLogger(StarClosetImageBackfill.class);
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final StarClosetImageStorage storage;
    private final boolean requested;
    public StarClosetImageBackfill(JdbcTemplate jdbc,PlatformTransactionManager manager,
        StarClosetImageStorage storage,@Value("${STARCLOSET_STORAGE_BACKFILL:false}") boolean requested){
        this.jdbc=jdbc;this.tx=new TransactionTemplate(manager);this.storage=storage;this.requested=requested;
    }
    @Override public void run(ApplicationArguments args){
        if(!requested||!storage.enabled())return;
        try{
            int covers=copy(true),items=copy(false);
            log.info("StarCloset image backfill verified: {} covers, {} items",covers,items);
        }catch(RuntimeException ex){
            log.warn("StarCloset image backfill stopped; legacy SQL images retained: {}",ex.getClass().getSimpleName());
        }
    }
    private int copy(boolean cover){
        String table=cover?"starcloset_event_cover":"starcloset_item_draft";
        String idCol=cover?"event_id":"id";
        String bytesCol=cover?"preview_bytes":"image_bytes";
        String keyCol=cover?"preview_object_key":"image_object_key";
        String family=cover?"events":"items",variant=cover?"cover":"image";
        var ids=jdbc.query("SELECT "+idCol+" FROM "+table+" WHERE "+keyCol+
            " IS NULL OR thumbnail_object_key IS NULL ORDER BY "+idCol+" LIMIT 20",
            (rs,n)->rs.getObject(1,UUID.class));
        int count=0;
        for(UUID id:ids){
            tx.executeWithoutResult(s->{
                var rows=jdbc.query("SELECT "+bytesCol+",thumbnail_bytes,"+keyCol+",thumbnail_object_key FROM "+
                    table+" WHERE "+idCol+"=? FOR UPDATE",
                    (rs,n)->new ImageRow(rs.getBytes(1),rs.getBytes(2),rs.getString(3),rs.getString(4)),id);
                if(rows.isEmpty())return;
                ImageRow row=rows.getFirst();
                String key=row.key()==null?storage.store(family,id,variant,row.image()):row.key();
                String thumbnail=row.thumbKey()==null?storage.store(family,id,"thumbnail",row.thumb()):row.thumbKey();
                jdbc.update("UPDATE "+table+" SET "+keyCol+"=?,thumbnail_object_key=? WHERE "+idCol+"=?",key,thumbnail,id);
            });
            count++;
        }
        return count;
    }
    private record ImageRow(byte[] image,byte[] thumb,String key,String thumbKey){}
}
