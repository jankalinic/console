package io.streamshub.systemtests.setup.ldap;

/**
 * Fixed directory contents of the {@code rroemhild/test-openldap} test fixture used by
 * {@link LdapInstanceSetup}. Base DN {@code dc=planetexpress,dc=com}; users and groups both
 * live under {@code ou=people,dc=planetexpress,dc=com}. See
 * <a href="https://github.com/rroemhild/docker-test-openldap">docker-test-openldap</a>.
 */
public class LdapTestConfig {

    private LdapTestConfig() {}

    public static final String BASE_DN = "dc=planetexpress,dc=com";
    public static final String PEOPLE_BASE_DN = "ou=people," + BASE_DN;

    public static final String ADMIN_BIND_DN = "cn=admin," + BASE_DN;
    public static final String ADMIN_BIND_PASSWORD = "GoodNewsEveryone";

    // Member of the "ship_crew" group
    public static final String USER_FRY = "fry";
    // Not a member of any group
    public static final String USER_ZOIDBERG = "zoidberg";

    public static final String GROUP_SHIP_CREW = "ship_crew";

    public static final String OIDC_GROUPS_CLAIM = "groups";
    public static final String SHIP_CREW_CONSOLE_ROLE = "dex-ship-crew";
}
