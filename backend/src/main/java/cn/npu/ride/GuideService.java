package cn.npu.ride;

import java.util.Map;
import java.util.ResourceBundle;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import static cn.npu.ride.ApiError.require;

@Service
public class GuideService {
    private static final ResourceBundle MESSAGES = ResourceBundle.getBundle("b-guide-messages");
    private final JdbcTemplate db;

    public GuideService(JdbcTemplate db) {
        this.db = db;
    }

    public Object list(boolean admin, String q, String category, boolean faq, int page) {
        require(q.length() <= 100 && category.length() <= 32 && page >= 0 && page <= 100000, 400,
            MESSAGES.getString("query.invalid"));
        var where = admin ? " WHERE 1=1 " : " WHERE published=TRUE ";
        var categories =
            db.queryForList("SELECT DISTINCT category FROM ride_guides" + where + "ORDER BY category", String.class);
        var items = db.queryForList(
            "SELECT id,category,title,content,faq,published,revision,updated_at FROM ride_guides" + where + """
                AND (?='' OR category=?) AND (?=FALSE OR faq=TRUE)
                AND (?='' OR LOCATE(?,title)>0 OR LOCATE(?,content)>0)
                ORDER BY faq DESC,updated_at DESC,id DESC LIMIT 11 OFFSET ?
                """, category, category, faq, q, q, q, page * 10);
        return Map.of("categories", categories, "items", items.subList(0, Math.min(10, items.size())), "more",
            items.size() > 10);
    }

    public Object save(long actorId, WorkspaceController.Guide g) {
        if (g.id() == null) {
            db.update("INSERT INTO ride_guides(category,title,content,faq,published,editor) VALUES (?,?,?,?,?,?)",
                g.category().strip(), g.title().strip(), g.content().strip(), g.faq(), g.published(), actorId);
        } else {
            require(db.update("""
                UPDATE ride_guides SET category=?,title=?,content=?,faq=?,published=?,editor=?,
                revision=revision+1,updated_at=CURRENT_TIMESTAMP WHERE id=? AND revision=?
                """, g.category().strip(), g.title().strip(), g.content().strip(), g.faq(), g.published(), actorId,
                g.id(), g.revision()) == 1, 409, MESSAGES.getString("update.conflict"));
        }
        return Map.of("saved", true);
    }

    public Object delete(long id, int revision) {
        require(db.update("DELETE FROM ride_guides WHERE id=? AND revision=? AND published=FALSE", id, revision) == 1,
            409, MESSAGES.getString("delete.conflict"));
        return Map.of("deleted", true);
    }
}
