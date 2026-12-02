package io.streamshub.systemtests.security;

import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.Logger;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import io.streamshub.console.api.v1alpha1.Console;
import io.streamshub.console.api.v1alpha1.ConsoleBuilder;
import io.streamshub.console.api.v1alpha1.spec.networking.NetworkPolicyIngressSpecBuilder;
import io.streamshub.console.api.v1alpha1.spec.security.LdapUserMatcherBuilder;
import io.streamshub.console.api.v1alpha1.status.Condition;
import io.streamshub.systemtests.AbstractST;
import io.streamshub.systemtests.TestCaseConfig;
import io.streamshub.systemtests.constants.Constants;
import io.streamshub.systemtests.constants.TestTags;
import io.streamshub.systemtests.logs.LogWrapper;
import io.streamshub.systemtests.setup.console.ConsoleInstanceSetup;
import io.streamshub.systemtests.setup.strimzi.KafkaSetup;
import io.streamshub.systemtests.utils.Utils;
import io.streamshub.systemtests.utils.resourceutils.ClusterUtils;
import io.streamshub.systemtests.utils.resourceutils.NamespaceUtils;
import io.streamshub.systemtests.utils.resourceutils.ResourceUtils;
import io.streamshub.systemtests.utils.resourceutils.console.ConsoleUtils;

import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeerBuilder;
import io.skodjob.kubetest4j.KubeTestConstants;
import io.skodjob.kubetest4j.resources.KubeResourceManager;
import io.skodjob.kubetest4j.wait.Wait;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Tag(TestTags.REGRESSION)
class NetworkPolicyST extends AbstractST {

    private static final Logger LOGGER = LogWrapper.getLogger(NetworkPolicyST.class);
    private static TestCaseConfig tcc;

    @BeforeAll
    void testClassSetup() {
        tcc = Utils.getTestCaseConfig();
        NamespaceUtils.prepareNamespace(tcc.namespace());
        KafkaSetup.setupDefaultKafkaIfNeeded(tcc.namespace(), tcc.kafkaName());
    }

    @Test
    void testNetworkPoliciesNotCreatedByDefault() {
        String consoleName = "netpol-disabled-default";
        Console console = ConsoleInstanceSetup.getDefaultConsoleInstance(
                tcc.namespace(), consoleName, tcc.kafkaName(), tcc.kafkaUserName()).build();
        ConsoleInstanceSetup.setupIfNeeded(console);

        assertNull(ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-console-network-policy"),
                "No console NetworkPolicy should be created when NetworkPolicy generation is disabled by default");
        assertNull(ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-prometheus-network-policy"),
                "No Prometheus NetworkPolicy should be created when NetworkPolicy generation is disabled by default");
    }

    @Test
    void testNetworkPolicyEnabledWithCustomIngressPeers() {
        String consoleName = "netpol-custom-peers";
        var customPeer = new NetworkPolicyPeerBuilder()
                .withNewNamespaceSelector()
                    .withMatchLabels(Map.of("kubernetes.io/metadata.name", "ingress-nginx"))
                .endNamespaceSelector()
                .withNewPodSelector()
                    .withMatchLabels(Map.of("app.kubernetes.io/name", "ingress-nginx"))
                .endPodSelector()
                .build();

        Console console = ConsoleInstanceSetup.getDefaultConsoleInstance(
                tcc.namespace(), consoleName, tcc.kafkaName(), tcc.kafkaUserName())
            .editSpec()
                .withNewNetworking()
                    .withNewNetworkPolicy()
                        .withEnabled(true)
                        .withNewIngress()
                            .withFrom(customPeer)
                        .endIngress()
                    .endNetworkPolicy()
                .endNetworking()
            .endSpec()
            .build();

        ConsoleInstanceSetup.setupIfNeeded(console);

        NetworkPolicy consoleNetPol = ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-console-network-policy");
        assertNotNull(consoleNetPol, "Console NetworkPolicy should be created when NetworkPolicy generation is enabled");
        assertEquals(1, consoleNetPol.getSpec().getIngress().size());

        var consoleFrom = consoleNetPol.getSpec().getIngress().get(0).getFrom();
        // On OpenShift the operator also derives two default router-namespace peers.
        int expectedRouterPeers = ClusterUtils.isOcp() ? 2 : 0;
        assertEquals(expectedRouterPeers + 1, consoleFrom.size(),
                "Expected the custom ingress peer plus any OpenShift default router peers: " + consoleFrom);
        assertTrue(consoleFrom.stream().anyMatch(p -> p.getNamespaceSelector() != null
                        && "ingress-nginx".equals(p.getNamespaceSelector().getMatchLabels().get("kubernetes.io/metadata.name"))),
                "Console NetworkPolicy should allow the configured custom ingress peer: " + consoleFrom);

        NetworkPolicy promNetPol = ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-prometheus-network-policy");
        assertNotNull(promNetPol, "Prometheus NetworkPolicy should be created when NetworkPolicy generation is enabled");

        var promFrom = promNetPol.getSpec().getIngress().get(0).getFrom();
        assertEquals(2, promFrom.size(), "Prometheus NetworkPolicy should allow the console pod and the custom ingress peer: " + promFrom);
        assertTrue(promFrom.stream().anyMatch(p -> p.getPodSelector() != null
                        && "console".equals(p.getPodSelector().getMatchLabels().get("app.kubernetes.io/name"))),
                "Prometheus NetworkPolicy should allow ingress from the console pod: " + promFrom);
    }

    @Test
    void testIndeterminateIngressSourceWarningClearsOncePeerConfigured() {
        Assumptions.assumeFalse(ClusterUtils.isOcp(), "OpenShift always derives a default ingress source from the router");

        String consoleName = "netpol-indeterminate-warning";
        Console console = ConsoleInstanceSetup.getDefaultConsoleInstance(
                tcc.namespace(), consoleName, tcc.kafkaName(), tcc.kafkaUserName())
            .editSpec()
                .withNewNetworking()
                    .withNewNetworkPolicy()
                        .withEnabled(true)
                    .endNetworkPolicy()
                .endNetworking()
            .endSpec()
            .build();

        ConsoleInstanceSetup.setupIfNeeded(console);

        Console deployed = ResourceUtils.getKubeResource(Console.class, tcc.namespace(), consoleName);
        var warning = deployed.getStatus().getConditions().stream()
                .filter(c -> Condition.Types.WARNING.equals(c.getType()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Expected a Warning condition for indeterminate ingress source"));
        assertEquals(Condition.Reasons.INDETERMINATE_INGRESS_SOURCE, warning.getReason(), warning.toString());

        NetworkPolicy consoleNetPol = ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-console-network-policy");
        assertNotNull(consoleNetPol);
        var ingressRule = consoleNetPol.getSpec().getIngress().get(0);
        assertTrue(ingressRule.getFrom() == null || ingressRule.getFrom().isEmpty(),
                "NetworkPolicy should fail open (no from restriction) while the ingress source is indeterminate");

        LOGGER.info("Supplying an ingress peer to clear the warning on Console {}/{}", tcc.namespace(), consoleName);
        KubeResourceManager.get().kubeClient().getClient()
            .resources(Console.class)
            .inNamespace(tcc.namespace())
            .withName(consoleName)
            .edit(c -> {
                c.getSpec().getNetworking().getNetworkPolicy().setIngress(
                        new NetworkPolicyIngressSpecBuilder()
                                .withFrom(new NetworkPolicyPeerBuilder()
                                        .withNewNamespaceSelector()
                                            .withMatchLabels(Map.of("kubernetes.io/metadata.name", "my-ingress"))
                                        .endNamespaceSelector()
                                        .build())
                                .build());
                return c;
            });

        Wait.until("Warning condition to clear once an ingress peer is configured",
            KubeTestConstants.GLOBAL_POLL_INTERVAL_SHORT, KubeTestConstants.GLOBAL_TIMEOUT_MEDIUM,
            () -> {
                Console refreshed = ResourceUtils.getKubeResource(Console.class, tcc.namespace(), consoleName);
                return refreshed.getStatus().getConditions().stream()
                        .noneMatch(c -> Condition.Types.WARNING.equals(c.getType())
                                && Condition.Reasons.INDETERMINATE_INGRESS_SOURCE.equals(c.getReason()));
            });

        NetworkPolicy updatedNetPol = ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-console-network-policy");
        assertEquals(1, updatedNetPol.getSpec().getIngress().get(0).getFrom().size());
    }

    @Test
    void testOpenShiftDefaultRouterPeersCanBeDisabled() {
        Assumptions.assumeTrue(ClusterUtils.isOcp(), "OpenShift router default-allow peers only apply on OpenShift");

        String consoleName = "netpol-ocp-disable-default";
        Console console = ConsoleInstanceSetup.getDefaultConsoleInstance(
                tcc.namespace(), consoleName, tcc.kafkaName(), tcc.kafkaUserName())
            .editSpec()
                .withNewNetworking()
                    .withNewNetworkPolicy()
                        .withEnabled(true)
                    .endNetworkPolicy()
                .endNetworking()
            .endSpec()
            .build();

        ConsoleInstanceSetup.setupIfNeeded(console);

        NetworkPolicy consoleNetPol = ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-console-network-policy");
        assertNotNull(consoleNetPol);
        var defaultFrom = consoleNetPol.getSpec().getIngress().get(0).getFrom();
        assertEquals(2, defaultFrom.size(), "Expected the two OpenShift default router namespace peers: " + defaultFrom);

        LOGGER.info("Disabling default router peers and supplying a custom gateway peer on Console {}/{}", tcc.namespace(), consoleName);
        KubeResourceManager.get().kubeClient().getClient()
            .resources(Console.class)
            .inNamespace(tcc.namespace())
            .withName(consoleName)
            .edit(c -> {
                c.getSpec().getNetworking().getNetworkPolicy().setIngress(
                        new NetworkPolicyIngressSpecBuilder()
                                .withDisableDefaultFrom(true)
                                .withFrom(new NetworkPolicyPeerBuilder()
                                        .withNewNamespaceSelector()
                                            .withMatchLabels(Map.of("kubernetes.io/metadata.name", "custom-gateway"))
                                        .endNamespaceSelector()
                                        .build())
                                .build());
                return c;
            });

        Wait.until("Console NetworkPolicy to only allow the custom gateway peer",
            KubeTestConstants.GLOBAL_POLL_INTERVAL_SHORT, KubeTestConstants.GLOBAL_TIMEOUT_MEDIUM,
            () -> {
                NetworkPolicy updated = ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-console-network-policy");
                var from = updated.getSpec().getIngress().get(0).getFrom();
                return from.size() == 1
                        && "custom-gateway".equals(from.get(0).getNamespaceSelector().getMatchLabels().get("kubernetes.io/metadata.name"));
            });
    }

    @Test
    void testDexNetworkPolicyAllowsConsolePodWhenLdapConfigured() {
        Assumptions.assumeFalse(ClusterUtils.isOcp(),
                "spec.security.ldap on OpenShift requires platform version 4.19+ or the RouteExternalCertificate feature gate");

        String consoleName = "netpol-dex-ldap";
        Console console = new ConsoleBuilder()
            .withMetadata(new ObjectMetaBuilder()
                .withName(consoleName)
                .withNamespace(tcc.namespace())
                .build())
            .withNewSpec()
                .withHostname(ConsoleUtils.getConsoleUiHostname(consoleName))
                .withNewNetworking()
                    .withNewNetworkPolicy()
                        .withEnabled(true)
                    .endNetworkPolicy()
                .endNetworking()
                .withNewSecurity()
                    .withNewLdap()
                        .withHost("ldap.invalid.example:636")
                        .withBindDN("cn=admin,dc=example,dc=com")
                        .withStartTLS(Boolean.TRUE)
                        .withNewUserSearch()
                            .withBaseDN("ou=people,dc=example,dc=com")
                            .withUsername("uid")
                        .endUserSearch()
                        .withNewGroupSearch()
                            .withBaseDN("ou=groups,dc=example,dc=com")
                            .withUserMatchers(List.of(new LdapUserMatcherBuilder()
                                    .withUserAttr("DN")
                                    .withGroupAttr("member")
                                    .build()))
                        .endGroupSearch()
                    .endLdap()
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

        // The LDAP host is unreachable on purpose: Dex NetworkPolicy generation only
        // depends on Dex being configured, not on the Dex pod becoming Ready, so we
        // assert on the generated resource directly instead of waiting for the Console
        // to reach the overall Ready condition.
        LOGGER.info("Creating Console {}/{} with LDAP security to trigger Dex NetworkPolicy generation", tcc.namespace(), consoleName);
        KubeResourceManager.get().createResourceWithoutWait(console);

        Wait.until(String.format("Dex NetworkPolicy to be created for Console %s/%s", tcc.namespace(), consoleName),
            KubeTestConstants.GLOBAL_POLL_INTERVAL_SHORT, KubeTestConstants.GLOBAL_TIMEOUT_MEDIUM,
            () -> ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-dex-network-policy") != null);

        NetworkPolicy dexNetPol = ResourceUtils.getKubeResource(NetworkPolicy.class, tcc.namespace(), consoleName + "-dex-network-policy");
        assertEquals(1, dexNetPol.getSpec().getIngress().size());
        var ingressRule = dexNetPol.getSpec().getIngress().get(0);
        assertEquals(5556, ingressRule.getPorts().get(0).getPort().getIntVal());
        assertTrue(ingressRule.getFrom().stream().anyMatch(p -> p.getPodSelector() != null
                        && "console".equals(p.getPodSelector().getMatchLabels().get("app.kubernetes.io/name"))),
                "Dex NetworkPolicy should allow ingress from the console pod: " + ingressRule.getFrom());
    }
}
