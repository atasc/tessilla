package app.tessilla.s3;

import org.w3c.dom.Element;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Who can do what with a bucket or an object: its access control list. Each object has its own; a
 * folder has none, being only the start of keys.
 *
 * @param owner  the account that owns it, which can always change its list
 * @param grants the permissions, in order, of each grantee
 */
record Acl(Grantee owner, Map<Grantee, Set<Permission>> grants) {

  /**
   * Everybody, even without an account: what makes a file public.
   */
  static final Grantee ALL_USERS = Grantee.group("http://acs.amazonaws.com/groups/global/AllUsers");
  /**
   * Anyone with an account of AWS, of any company: almost as public as {@link #ALL_USERS}.
   */
  static final Grantee AUTHENTICATED_USERS =
      Grantee.group("http://acs.amazonaws.com/groups/global/AuthenticatedUsers");

  enum Permission {
    READ, WRITE, READ_ACP, WRITE_ACP, FULL_CONTROL
  }

  /**
   * An account, by its canonical id, or a group, by its address.
   */
  record Grantee(boolean group, String id, String name) {

    static Grantee user(String id, String name) {
      return new Grantee(false, id, name);
    }

    static Grantee group(String uri) {
      return new Grantee(true, uri, "");
    }

    /**
     * Two grantees are the same if they have the same id: the name is only shown.
     */
    @Override
    public boolean equals(Object other) {
      return other instanceof Grantee grantee && grantee.group == group && grantee.id.equals(id);
    }

    @Override
    public int hashCode() {
      return id.hashCode();
    }
  }

  Acl {
    var copied = new LinkedHashMap<Grantee, Set<Permission>>();
    grants.forEach((grantee, permissions) -> {
      if (!permissions.isEmpty()) {
        copied.computeIfAbsent(grantee, _ -> EnumSet.noneOf(Permission.class)).addAll(permissions);
      }
    });
    grants = copied;
  }

  /**
   * Only the owner, with full control: what a new object has.
   */
  static Acl privateTo(Grantee owner) {
    return new Acl(owner, Map.of(owner, Set.of(Permission.FULL_CONTROL)));
  }

  Set<Permission> of(Grantee grantee) {
    var found = grants.get(grantee);
    return found == null ? Set.of() : found;
  }

  /**
   * Whether anyone, even without an account, can read it.
   */
  boolean isPublic() {
    return of(ALL_USERS).contains(Permission.READ) || of(ALL_USERS).contains(Permission.FULL_CONTROL);
  }

  /**
   * The same grants for an object owned by someone else: what was granted to the owner of this list
   * is granted to the other owner instead.
   */
  Acl forOwner(Grantee other) {
    var moved = new LinkedHashMap<Grantee, Set<Permission>>();
    grants.forEach((grantee, permissions) -> moved.merge(grantee.equals(owner) ? other : grantee,
        EnumSet.copyOf(permissions), (a, b) -> {
          a.addAll(b);
          return a;
        }));
    return new Acl(other, moved);
  }

  static Acl parse(Element root) {
    var ownerElement = Xml.children(root, "Owner");
    var owner = ownerElement.isEmpty() ? Grantee.user("", "")
        : Grantee.user(Xml.text(ownerElement.getFirst(), "ID"), Xml.text(ownerElement.getFirst(), "DisplayName"));
    var grants = new LinkedHashMap<Grantee, Set<Permission>>();
    for (var list : Xml.children(root, "AccessControlList")) {
      for (var grant : Xml.children(list, "Grant")) {
        var grantees = Xml.children(grant, "Grantee");
        if (grantees.isEmpty()) {
          continue;
        }
        var element = grantees.getFirst();
        Grantee grantee;
        if (!Xml.text(element, "URI").isEmpty()) {
          grantee = Grantee.group(Xml.text(element, "URI"));
        } else if (!Xml.text(element, "ID").isEmpty()) {
          grantee = Grantee.user(Xml.text(element, "ID"), Xml.text(element, "DisplayName"));
        } else {
          // By e-mail: only some regions had them, and S3 answers with the id.
          continue;
        }
        try {
          grants.computeIfAbsent(grantee, _ -> EnumSet.noneOf(Permission.class))
              .add(Permission.valueOf(Xml.text(grant, "Permission")));
        } catch (IllegalArgumentException _) {
          // A permission of a later version of S3: kept out, rather than guessed.
        }
      }
    }
    return new Acl(owner, grants);
  }

  String xml() {
    var xml = new StringBuilder("<AccessControlPolicy xmlns=\"http://s3.amazonaws.com/doc/2006-03-01/\">")
        .append("<Owner><ID>").append(Xml.escape(owner.id())).append("</ID></Owner><AccessControlList>");
    grants.forEach((grantee, permissions) -> {
      for (var permission : permissions) {
        xml.append("<Grant><Grantee xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" xsi:type=\"")
            .append(grantee.group() ? "Group\"><URI>" : "CanonicalUser\"><ID>")
            .append(Xml.escape(grantee.id()))
            .append(grantee.group() ? "</URI>" : "</ID>")
            .append("</Grantee><Permission>").append(permission).append("</Permission></Grant>");
      }
    });
    return xml.append("</AccessControlList></AccessControlPolicy>").toString();
  }
}
