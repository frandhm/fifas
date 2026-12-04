package duoc.kafkaService.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import duoc.kafkaService.model.AlertaVenta;
import duoc.kafkaService.model.Venta;
import org.apache.kafka.common.serialization.Serdes;
import org.apache.kafka.streams.StreamsBuilder;
import org.apache.kafka.streams.kstream.Branched;
import org.apache.kafka.streams.kstream.Consumed;
import org.apache.kafka.streams.kstream.KStream;
import org.apache.kafka.streams.kstream.Named;
import org.apache.kafka.streams.kstream.Produced;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Map;

@Configuration
public class VentasTopology {
    private static final Logger log = LoggerFactory.getLogger(VentasTopology.class);
    private final ObjectMapper mapper = new ObjectMapper();

    @Bean
    public KStream<String, String> ventasStream(StreamsBuilder builder,
            @Value("${app.umbral-venta-grande}") double umbral) {

        KStream<String, String> entrada = builder.stream(KafkaConfig.VENTAS,
                Consumed.with(Serdes.String(), Serdes.String()));

        // Separa válidas e inválidas (JSON roto o monto/cantidad no positivos)
        Map<String, KStream<String, String>> ramas = entrada
                .split(Named.as("venta-"))
                .branch((k, json) -> esValida(json), Branched.as("ok"))
                .defaultBranch(Branched.as("error"));

        // Rama de errores -> DLT
        ramas.get("venta-error")
                .peek((k, json) -> log.warn("Venta inválida enviada al DLT: {}", json))
                .to(KafkaConfig.VENTAS_DLT, Produced.with(Serdes.String(), Serdes.String()));

        // Rama válida -> detección de venta grande
        ramas.get("venta-ok")
                .mapValues(this::parsear)
                .peek((k, v) -> log.info("Venta procesada: {} total={}", v.productoId(), v.total()))
                .filter((k, v) -> v.total() > umbral)
                .mapValues(v -> new AlertaVenta(v.productoId(), v.cantidad(), v.total(),
                        "Venta de alto valor", "ALTA", v.timestamp()))
                .peek((k, a) -> log.warn("ALERTA generada: {} total={}", a.productoId(), a.total()))
                .mapValues(this::serializar)
                .to(KafkaConfig.ALERTAS, Produced.with(Serdes.String(), Serdes.String()));

        return entrada;
    }

    private boolean esValida(String json) {
        Venta v = parsear(json);
        return v != null && v.total() != null && v.total() > 0
                && v.cantidad() != null && v.cantidad() > 0;
    }

    private Venta parsear(String json) {
        try { return mapper.readValue(json, Venta.class); }
        catch (Exception e) { return null; }
    }

    private String serializar(AlertaVenta a) {
        try { return mapper.writeValueAsString(a); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
}