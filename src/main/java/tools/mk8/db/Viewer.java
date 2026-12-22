package tools.mk8.db;

import tools.mk8.model.Models.EnterpriseOrg;

import java.util.Optional;

/**
 * Who is looking at the catalog, and the one rule of what they see: PUBLIC is for everyone, ENTERPRISE
 * for any active customer, PRIVATE_ORG for its own organization (for nobody while it has none).
 */
public record Viewer(boolean admin, Long orgId) {

    public static final Viewer ADMIN = new Viewer(true, null);
    public static final Viewer VISITOR = new Viewer(false, null);

    public static Viewer of(Optional<EnterpriseOrg> org) {
        return org.filter(EnterpriseOrg::isActive).map(o -> new Viewer(false, o.id())).orElse(VISITOR);
    }

    public boolean sees(String visibility, Long itemOrgId) {
        if (admin || "PUBLIC".equals(visibility)) return true;
        if (orgId == null) return false;
        return "ENTERPRISE".equals(visibility) || ("PRIVATE_ORG".equals(visibility) && orgId.equals(itemOrgId));
    }

    /** The same rule as a SQL condition on a plugins/recipes row. */
    String sql(String alias) {
        if (admin) return "TRUE";
        String v = alias + ".visibility";
        if (orgId == null) return "(" + v + " = 'PUBLIC')";
        return "(" + v + " IN ('PUBLIC', 'ENTERPRISE') OR (" + v + " = 'PRIVATE_ORG' AND " + alias + ".org_id = " + orgId + "))";
    }
}
