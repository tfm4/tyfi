package local.household.finance;

import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/api/workspace")
public class WorkspaceController {
  public static final Set<String> FEATURES =
      Set.of(
          "budgets",
          "goals",
          "debt",
          "bills",
          "insights",
          "investments",
          "retirement",
          "reports",
          "forecast",
          "anomalies");
  public static final Set<String> WIDGETS =
      Set.of(
          "netWorth",
          "monthly",
          "spending",
          "groceries",
          "connections",
          "budgets",
          "goals",
          "bills",
          "recent");
  private final JdbcTemplate db;
  private final JsonMapper json;

  public WorkspaceController(JdbcTemplate db, JsonMapper json) {
    this.db = db;
    this.json = json;
  }

  public record Preferences(
      long revision,
      boolean configured,
      List<String> features,
      List<String> widgets,
      String theme) {
    public Preferences(
        long revision, boolean configured, List<String> features, List<String> widgets) {
      this(revision, configured, features, widgets, null);
    }
  }

  @GetMapping
  @Transactional
  public Preferences get() {
    db.update(
        "insert into workspace_preference(id,features,widgets)"
            + " values(1,'[\"bills\",\"insights\"]','[\"netWorth\",\"monthly\",\"recent\"]') on"
            + " conflict do nothing");
    return db.queryForObject(
        "select * from workspace_preference where id=1",
        (rs, i) ->
            new Preferences(
                rs.getLong("revision"),
                rs.getBoolean("configured"),
                read(rs.getString("features")),
                read(rs.getString("widgets")),
                rs.getString("theme")));
  }

  @SuppressWarnings("unchecked")
  private List<String> read(String s) {
    return json.readValue(s, List.class);
  }

  public static void validate(Preferences p) {
    if (p == null
        || p.revision() < 0
        || p.features() == null
        || p.widgets() == null
        || (p.theme() != null && !"dark".equals(p.theme()))
        || p.features().size() > FEATURES.size()
        || p.widgets().size() > WIDGETS.size()
        || p.features().stream().anyMatch(Objects::isNull)
        || p.widgets().stream().anyMatch(Objects::isNull)
        || !FEATURES.containsAll(p.features())
        || !WIDGETS.containsAll(p.widgets())
        || new HashSet<>(p.features()).size() != p.features().size()
        || new HashSet<>(p.widgets()).size() != p.widgets().size())
      throw new IllegalArgumentException("Choose supported, unique features and widgets");
  }

  @PutMapping
  @Transactional
  public Preferences save(@RequestBody Preferences p) {
    validate(p);
    get();
    if (db.update(
            "update workspace_preference set"
                + " features=?::jsonb,widgets=?::jsonb,theme=coalesce(?,theme),configured=true,revision=revision+1,updated_at=now()"
                + " where id=1 and revision=?",
            json.writeValueAsString(p.features()),
            json.writeValueAsString(p.widgets()),
            p.theme(),
            p.revision())
        != 1)
      throw new ResponseStatusException(
          HttpStatus.CONFLICT, "Workspace changed in another window. Reload before saving.");
    return get();
  }
}
