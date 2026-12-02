package io.streamshub.systemtests.setup.ldap;

import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import io.streamshub.systemtests.utils.WaitUtils;
import io.streamshub.systemtests.utils.resourceutils.ResourceUtils;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.ServiceBuilder;
import io.fabric8.kubernetes.api.model.apps.Deployment;
import io.fabric8.kubernetes.api.model.apps.DeploymentBuilder;
import io.skodjob.kubetest4j.resources.KubeResourceManager;

/**
 * Deploys the {@code rroemhild/test-openldap} fixture (base DN {@code dc=planetexpress,dc=com},
 * see {@link LdapTestConfig}) as plain Kubernetes {@code Deployment}/{@code Service} resources.
 * No operator is involved; the real Console operator only deploys Dex, which this LDAP server
 * acts as the upstream identity source for.
 */
public class LdapInstanceSetup {

    private static final Logger LOGGER = LogManager.getLogger(LdapInstanceSetup.class);

    public static final String NAME = "test-openldap";
    private static final String IMAGE = "rroemhild/test-openldap:latest";
    // The image listens on non-standard internal ports; the Service re-exposes plain LDAP on 389.
    private static final int CONTAINER_PORT = 10389;
    public static final int SERVICE_PORT = 389;

    private LdapInstanceSetup() {}

    public static String getHost(String namespace) {
        return NAME + "." + namespace + ".svc.cluster.local:" + SERVICE_PORT;
    }

    public static void setupIfNeeded(String namespace) {
        if (ResourceUtils.getKubeResource(Deployment.class, namespace, NAME) != null) {
            LOGGER.info("Skipping test LDAP server deployment in namespace '{}', it is already deployed", namespace);
            return;
        }

        LOGGER.info("----------- Deploy test LDAP server -----------");
        Map<String, String> labels = Map.of("app", NAME);

        Deployment deployment = new DeploymentBuilder()
            .withMetadata(new ObjectMetaBuilder()
                .withName(NAME)
                .withNamespace(namespace)
                .build())
            .withNewSpec()
                .withReplicas(1)
                .withNewSelector()
                    .withMatchLabels(labels)
                .endSelector()
                .withNewTemplate()
                    .withNewMetadata()
                        .withLabels(labels)
                    .endMetadata()
                    .withNewSpec()
                        .addNewContainer()
                            .withName(NAME)
                            .withImage(IMAGE)
                            .addNewPort()
                                .withContainerPort(CONTAINER_PORT)
                            .endPort()
                            .withNewReadinessProbe()
                                .withNewTcpSocket()
                                    .withNewPort(CONTAINER_PORT)
                                .endTcpSocket()
                                .withInitialDelaySeconds(10)
                                .withPeriodSeconds(5)
                                .withFailureThreshold(12)
                            .endReadinessProbe()
                        .endContainer()
                    .endSpec()
                .endTemplate()
            .endSpec()
            .build();

        var service = new ServiceBuilder()
            .withMetadata(new ObjectMetaBuilder()
                .withName(NAME)
                .withNamespace(namespace)
                .build())
            .withNewSpec()
                .withSelector(labels)
                .addNewPort()
                    .withName("ldap")
                    .withPort(SERVICE_PORT)
                    .withNewTargetPort(CONTAINER_PORT)
                .endPort()
            .endSpec()
            .build();

        KubeResourceManager.get().createResourceWithoutWait(List.of(deployment, service).toArray(HasMetadata[]::new));
        WaitUtils.waitForDeploymentWithPrefixIsReady(namespace, NAME);
        LOGGER.info("Test LDAP server deployed and reachable at '{}'", getHost(namespace));
    }
}
