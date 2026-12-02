package io.streamshub.systemtests.auth;

import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.streamshub.console.api.v1alpha1.Console;
import io.streamshub.console.api.v1alpha1.ConsoleBuilder;
import io.streamshub.console.api.v1alpha1.spec.security.LdapUserMatcherBuilder;
import io.streamshub.console.api.v1alpha1.spec.security.RoleBuilder;
import io.streamshub.console.api.v1alpha1.spec.security.Rule;
import io.streamshub.console.api.v1alpha1.spec.security.SubjectBuilder;
import io.streamshub.console.config.security.ResourceTypes;
import io.streamshub.systemtests.AbstractST;
import io.streamshub.systemtests.TestCaseConfig;
import io.streamshub.systemtests.constants.Constants;
import io.streamshub.systemtests.constants.TestTags;
import io.streamshub.systemtests.locators.KafkaDashboardPageSelectors;
import io.streamshub.systemtests.logs.LogWrapper;
import io.streamshub.systemtests.setup.console.ConsoleInstanceSetup;
import io.streamshub.systemtests.setup.ldap.LdapInstanceSetup;
import io.streamshub.systemtests.setup.ldap.LdapTestConfig;
import io.streamshub.systemtests.setup.strimzi.KafkaSetup;
import io.streamshub.systemtests.utils.Utils;
import io.streamshub.systemtests.utils.playwright.PwUtils;
import io.streamshub.systemtests.utils.resourceutils.NamespaceUtils;
import io.streamshub.systemtests.utils.resourceutils.console.ConsoleUtils;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;

/**
 * End-to-end login coverage for the operator-managed Dex identity broker, backed by a real
 * test LDAP server ({@link LdapInstanceSetup}) rather than an external OIDC provider like
 * Keycloak (see {@link AuthST}). The Console only declares {@code spec.security.ldap}; the
 * operator deploys Dex itself and auto-wires the Console's own OIDC client to it.
 */
@Tag(TestTags.REGRESSION)
class DexST extends AbstractST {

    private static final Logger LOGGER = LogWrapper.getLogger(DexST.class);
    private TestCaseConfig tcc;

    @Test
    void testShipCrewMemberCanAccessAssignedKafkaCluster() {
        LOGGER.info("Verify LDAP user '{}' (member of '{}') can log in via Dex and access Kafka cluster '{}'",
                LdapTestConfig.USER_FRY, LdapTestConfig.GROUP_SHIP_CREW, tcc.kafkaName());
        PwUtils.loginWithLdapUser(tcc, LdapTestConfig.USER_FRY, LdapTestConfig.USER_FRY);

        PwUtils.waitForContainsText(tcc, KafkaDashboardPageSelectors.KDPS_CURRENTLY_LOGGED_USER_BUTTON, LdapTestConfig.USER_FRY, true);
        PwUtils.waitForLocatorCount(tcc, 1, KafkaDashboardPageSelectors.KDPS_KAFKA_CLUSTER_LIST_ITEMS, true);
        PwUtils.waitForContainsText(tcc, KafkaDashboardPageSelectors.KDPS_KAFKA_CLUSTER_LIST_ITEMS, tcc.kafkaName(), false);

        PwUtils.logoutUser(tcc, LdapTestConfig.USER_FRY, true);
    }

    @Test
    void testUnmappedLdapUserSeesNoKafkaClusters() {
        LOGGER.info("Verify LDAP user '{}' (not a member of any mapped group) sees no Kafka clusters", LdapTestConfig.USER_ZOIDBERG);
        PwUtils.loginWithLdapUser(tcc, LdapTestConfig.USER_ZOIDBERG, LdapTestConfig.USER_ZOIDBERG);

        PwUtils.waitForContainsText(tcc, KafkaDashboardPageSelectors.KDPS_CURRENTLY_LOGGED_USER_BUTTON, LdapTestConfig.USER_ZOIDBERG, true);
        PwUtils.waitForContainsText(tcc, KafkaDashboardPageSelectors.KDPS_KAFKA_CLUSTER_LIST_ITEMS, "No data available", false);

        PwUtils.logoutUser(tcc, LdapTestConfig.USER_ZOIDBERG, true);
    }

    @BeforeAll
    void testClassSetup() {
        tcc = Utils.getTestCaseConfig();
        NamespaceUtils.prepareNamespace(tcc.namespace());
        KafkaSetup.setupDefaultKafkaIfNeeded(tcc.namespace(), tcc.kafkaName());
        LdapInstanceSetup.setupIfNeeded(tcc.namespace());

        Console console = new ConsoleBuilder()
            .withMetadata(new ObjectMetaBuilder()
                .withName(tcc.consoleInstanceName())
                .withNamespace(tcc.namespace())
                .build())
            .withNewSpec()
                .withHostname(ConsoleUtils.getConsoleUiHostname(tcc.consoleInstanceName()))
                .withNewSecurity()
                    .withNewLdap()
                        .withHost(LdapInstanceSetup.getHost(tcc.namespace()))
                        .withInsecureNoSSL(true)
                        .withBindDN(LdapTestConfig.ADMIN_BIND_DN)
                        .withNewBindSecret()
                            .withValue(LdapTestConfig.ADMIN_BIND_PASSWORD)
                        .endBindSecret()
                        .withNewUserSearch()
                            .withBaseDN(LdapTestConfig.PEOPLE_BASE_DN)
                            .withUsername("uid")
                            .withIdAttr("uid")
                            .withEmailAttr("mail")
                            .withNameAttr("cn")
                            .withPreferredUsernameAttr("uid")
                        .endUserSearch()
                        .withNewGroupSearch()
                            .withBaseDN(LdapTestConfig.PEOPLE_BASE_DN)
                            .withNameAttr("cn")
                            .withUserMatchers(new LdapUserMatcherBuilder()
                                    .withUserAttr("DN")
                                    .withGroupAttr("member")
                                    .build())
                        .endGroupSearch()
                    .endLdap()
                    .addToSubjects(new SubjectBuilder()
                            .withClaim(LdapTestConfig.OIDC_GROUPS_CLAIM)
                            .addToInclude(LdapTestConfig.GROUP_SHIP_CREW)
                            .addToRoleNames(LdapTestConfig.SHIP_CREW_CONSOLE_ROLE)
                            .build())
                    .addToRoles(new RoleBuilder()
                            .withName(LdapTestConfig.SHIP_CREW_CONSOLE_ROLE)
                            .addNewRule()
                                .withResources(ResourceTypes.Global.KAFKAS.value())
                                .withResourceNames(tcc.kafkaName())
                                .withPrivileges(Rule.Privilege.ALL)
                            .endRule()
                            .build())
                .endSecurity()
                .addNewKafkaCluster()
                    .withName(tcc.kafkaName())
                    .withNamespace(tcc.namespace())
                    .withListener(Constants.SECURE_LISTENER_NAME)
                    .withNewCredentials()
                        .withNewKafkaUser()
                            .withName(tcc.kafkaUserName())
                        .endKafkaUser()
                    .endCredentials()
                .endKafkaCluster()
            .endSpec()
            .build();

        ConsoleInstanceSetup.setupIfNeeded(console);
    }

    @AfterAll
    void testClassTeardown() {
        tcc.playwright().close();
    }
}
