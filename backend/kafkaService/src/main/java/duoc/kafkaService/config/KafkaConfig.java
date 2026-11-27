package duoc.kafkaService.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafkaStreams;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
@EnableKafkaStreams
public class KafkaConfig {
    public static final String VENTAS = "ventas.registradas";
    public static final String ALERTAS = "ventas.alertas";
    public static final String ACTIVIDAD = "actividad.usuario";
    public static final String VENTAS_DLT = "ventas.registradas.dlt";

    private static final String SIETE_DIAS = "604800000";
    private static final String TREINTA_DIAS = "2592000000";

    // Topics principales: 3 particiones, 3 réplicas, retención 7 días
    @Bean public NewTopic ventasTopic() { return principal(VENTAS); }
    @Bean public NewTopic alertasTopic() { return principal(ALERTAS); }
    @Bean public NewTopic actividadTopic() { return principal(ACTIVIDAD); }

    // Topic de mensajes erróneos (DLT): retención más larga para poder revisarlos
    @Bean public NewTopic ventasDltTopic() {
        return TopicBuilder.name(VENTAS_DLT).partitions(3).replicas(3)
                .config("retention.ms", TREINTA_DIAS)
                .config("cleanup.policy", "delete")
                .build();
    }

    private NewTopic principal(String nombre) {
        return TopicBuilder.name(nombre).partitions(3).replicas(3)
                .config("retention.ms", SIETE_DIAS)      // cuánto tiempo se guardan
                .config("retention.bytes", "1073741824") // máx. 1 GB por partición
                .config("cleanup.policy", "delete")      // al vencer, se borran
                .config("min.insync.replicas", "2")      // con acks=all exige 2 copias
                .build();
    }
}