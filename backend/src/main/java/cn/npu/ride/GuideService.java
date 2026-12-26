package cn.npu.ride;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import static cn.npu.ride.ApiError.require;

@Service
public class GuideService {
    private static final ResourceBundle MESSAGES = ResourceBundle.getBundle("b-guide-messages");
    private final JdbcTemplate db;

    public GuideService(JdbcTemplate db) {
        this.db = db;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Object list(boolean admin, String q, String category, boolean faq, int page) {
        String keyword = q.strip();
        String selected = category.strip();
        require(keyword.length() <= 100 && selected.length() <= 32 && page >= 0 && page <= 100000, 400,
            MESSAGES.getString("query.invalid"));
        String where = admin ? " WHERE 1=1" : " WHERE published=TRUE";
        var categories =
            db.queryForList("SELECT DISTINCT category FROM ride_guides" + where + " ORDER BY category", String.class);
        var args = new ArrayList<Object>();
        if (!selected.isEmpty()) {
            where += " AND LOWER(category)=LOWER(?)";
            args.add(selected);
        }
        if (faq) {
            where += " AND faq=TRUE";
        }
        if (!keyword.isEmpty()) {
            where += " AND (LOCATE(LOWER(?),LOWER(title))>0 OR LOCATE(LOWER(?),LOWER(category))>0"
                + " OR LOCATE(LOWER(?),LOWER(content))>0)";
            args.addAll(List.of(keyword, keyword, keyword));
        }
        long total = db.queryForObject("SELECT COUNT(*) FROM ride_guides" + where, Long.class, args.toArray());
        int offset = page * 10;
        args.add(offset);
        var items =
            db.queryForList("SELECT id,category,title,content,faq,published,revision,updated_at FROM ride_guides"
                + where + " ORDER BY faq DESC,updated_at DESC,id DESC LIMIT 10 OFFSET ?", args.toArray());
        return Map.of("categories", categories, "items", items, "more", offset + items.size() < total, "total", total);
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
