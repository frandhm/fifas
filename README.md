# ⚽ Los FIFAS

Plataforma e-commerce de camisetas de fútbol con personalización, construida sobre una arquitectura distribuida de **microservicios** en **AWS** con **Angular 21**, **Spring Boot**, **Microsoft Entra ID (Azure AD)**, **Amazon API Gateway**, **RabbitMQ** y **Apache Kafka en modo KRaft**.

---

## 📐 Arquitectura General

```mermaid
flowchart TB
    U([Usuario / Navegador]) --> FE["Frontend Angular (:4200)<br/>Login con Azure Entra ID → JWT"]
    FE -->|HTTPS + Bearer JWT| APIGW["Amazon API Gateway<br/>Stage /fifas<br/>/api/usuarios, productos, carritos,<br/>notificaciones, solicitudes, mensajes,<br/>/api/rabbit, /api/kafka"]
    APIGW --> BFF["BFF Spring Boot (:8089)<br/>Valida JWT · ProxyController (IP privada)"]

    subgraph EC2["Microservicios en AWS EC2"]
        direction LR
        subgraph A["Instancia A (MC2)"]
            US["usuarioService :8082"]
            PS["productoService :8083"]
            CS["carritoService :8084"]
        end
        subgraph B["Instancia B (MC1)"]
            NS["notificacionService :8086"]
            SS["solicitudService :8087"]
            TS["soporteService :8088"]
        end
    end

    BFF --> A
    BFF --> B
    BFF --> RS["rabbit-service :8085"]
    BFF --> KS["kafkaService :8091"]

    A --> RDS[("AWS RDS MySQL<br/>(fifas-db)")]
    B --> RDS

    RS -->|Publica eventos| MQ[("RabbitMQ (Docker)<br/>AMQP :5672 / Panel :15672")]
    SS -->|solicitud.creada / consume| MQ
    NS -->|notificaciones_queue| MQ
    PS -->|producto_queue| MQ
    TS -->|soporte_queue| MQ
    MQ -.->|NACK → eventos_dlx| DLQ[("Colas DLQ (*_dlq)")]

    KS -->|Produce / Streams / Consume| KF[("Apache Kafka KRaft<br/>:9092 / :29092")]
    KUI["Kafka UI (:8090)"] -->|Bootstrap :29092| KF
```

### Recorrido de peticiones

1. El usuario inicia sesión en el frontend mediante **Microsoft Entra ID (Azure AD)** con **MSAL** y obtiene un **JWT**.
2. Angular envía las peticiones por **HTTPS** con `Authorization: Bearer <token>` hacia **Amazon API Gateway** (stage `/fifas`, configurado en [`frontend/src/environment/environment.ts`](frontend/src/environment/environment.ts)).
3. API Gateway reenvía el tráfico al **BFF** (`:8089`), donde [`SecurityConfig.java`](backend/bff/src/main/java/duoc/bff/config/SecurityConfig.java) valida el token JWT como **OAuth2 Resource Server** y [`ProxyController.java`](backend/bff/src/main/java/duoc/bff/controller/ProxyController.java) enruta cada `/api/{servicio}/**` hacia la instancia EC2 correspondiente por IP privada.
4. Los microservicios de dominio persisten sus entidades en **Amazon RDS MySQL (`fifas-db`)** mediante **Spring Data JPA** y se comunican de forma asíncrona con **RabbitMQ** y **Apache Kafka**.

---

## ☁️ Infraestructura Cloud (AWS)

El entorno en **AWS (`us-east-1` — N. Virginia)** está compuesto por:

- **Amazon API Gateway:** Puerta de entrada HTTPS con stage `/fifas` para exponer `/api/usuarios`, `/api/productos`, `/api/carritos`, `/api/notificaciones`, `/api/solicitudes`, `/api/mensajes`, `/api/rabbit` y `/api/kafka`.
- **Amazon EC2 (`t3.micro`):** Instancias dentro de la VPC privada (`vpc-09267be7706ab4133`, con grupos de seguridad `default`, `sg_ec2` y `sg_rds`):
  - **BFF:** Ejecuta `bff` en el puerto `8089`.
  - **Instancia A (`MC2`):** Ejecuta `usuarioService` (`:8082`), `productoService` (`:8083`) y `carritoService` (`:8084`).
  - **Instancia B (`MC1`):** Ejecuta `notificacionService` (`:8086`), `solicitudService` (`:8087`) y `soporteService` (`:8088`).
  - **Instancia de mensajería:** Aloja `rabbit-service` (`:8085`) y RabbitMQ en Docker (`:5672` AMQP / `:15672` panel de administración), además del nodo para `kafkaService` (`:8091`).
- **Amazon RDS (`fifas-db`):** Base de datos **MySQL** (`db.t3.micro`) sin acceso público directo a Internet, consumida por los 6 microservicios de dominio a través de entidades y repositorios JPA.

---

## 🔐 Autenticación y Seguridad (IDaaS)

El sistema utiliza **Microsoft Entra ID (Azure AD)** bajo **OAuth 2.0 / OpenID Connect**:

- **Frontend:** Implementado con `@azure/msal-angular` y `@azure/msal-browser` mediante flujo redirect ([`msal-config.ts`](frontend/src/app/core/auth/msal-config.ts)), protección de rutas ([`auth.guard.ts`](frontend/src/app/core/guards/auth.guard.ts)) e interceptor HTTP ([`api-auth.interceptor.ts`](frontend/src/app/core/auth/api-auth.interceptor.ts)) que adjunta el token Bearer con el scope `api://{clientId}/access_as_user`.
- **Backend (BFF y microservicios):** Configurados como **OAuth2 Resource Server** validando `issuer-uri` y `audiences` del tenant. El BFF además convierte el claim `roles` en autoridades `ROLE_*` para el control de acceso a rutas administrativas (`/api/admin/**`).

---

## 🐇 Mensajería Asíncrona con RabbitMQ y DLQ

```mermaid
flowchart LR
    P["Eventos publicados<br/>sesion.iniciada · carrito.agregado<br/>perfil.actualizado · compra.confirmada<br/>soporte.mensaje · carrito.confirmado<br/>solicitud.creada"] --> EX["eventos_exchange<br/>(DirectExchange)"]

    EX --> NQ["notificaciones_queue"] --> NS["notificacionService → MySQL"]
    EX --> SQ["soporte_queue"] --> TS["soporteService → MySQL"]
    EX --> RQ["solicitudes_queue"] --> SS["solicitudService → MySQL"]
    EX --> PQ["producto_queue"] --> PS["productoService (suma unidadesVendidas)"]

    NQ -.->|basicNack| DLX["eventos_dlx"]
    SQ -.->|basicNack| DLX
    RQ -.->|basicNack| DLX
    PQ -.->|basicNack| DLX

    DLX --> NDLQ["notificaciones_dlq"]
    DLX --> SDLQ["soporte_dlq"]
    DLX --> RDLQ["solicitudes_dlq"]
    DLX --> PDLQ["producto_dlq"]
```

- **Administración y publicación (`rabbit-service :8085`):** [`RabbitMQConfig.java`](backend/rabbit-service/src/main/java/duoc/rabbit_service/RabbitMQConfig.java) declara al iniciar (`ApplicationRunner`) el exchange principal `eventos_exchange`, el Dead Letter Exchange `eventos_dlx`, las 4 colas durables principales, las 4 colas DLQ y sus bindings. [`EventoController.java`](backend/rabbit-service/src/main/java/duoc/rabbit_service/EventoController.java) expone `POST /api/rabbit/eventos/{routingKey}` adjuntando el encabezado `propietario` extraído del JWT.
- **Productores y consumidores:**
  - `notificacionService` (`NotificacionListener`) consume `notificaciones_queue` y guarda notificaciones en MySQL.
  - `soporteService` (`SoporteListener`) consume `soporte_queue` y registra tickets de soporte en MySQL.
  - `solicitudService` (`SolicitudListener`) consume `solicitudes_queue`, persiste las órdenes y publica `solicitud.creada` en `eventos_exchange`.
  - `productoService` (`ProductoListener`) consume `producto_queue` y actualiza `unidadesVendidas` de cada producto en MySQL.
- **Manejo de errores y DLQ:** Todos los consumidores operan con `acknowledge-mode=manual` y `default-requeue-rejected=false`. Si un mensaje es válido confirman con `basicAck`; si falla la validación o ocurre una excepción ejecutan `basicNack(tag, false, false)` para derivar el mensaje a `eventos_dlx` y almacenarlo en su `*_dlq` correspondiente sin reencolado infinito.

---

## ⚡ Streaming y Eventos con Apache Kafka (Modo KRaft)

Para la arquitectura Kafka se utiliza **Apache Kafka `3.8.0` en modo KRaft** (consenso integrado `broker,controller` sin ZooKeeper), gestionado mediante [`infra/docker-compose.yml`](infra/docker-compose.yml) junto con **Kafka UI** (`provectuslabs/kafka-ui:latest`).

```mermaid
flowchart LR
    FC["Frontend (compra)"] -->|POST /api/kafka/eventos/ventas.registradas| KS["kafkaService :8091"]
    KS --> T1[("ventas.registradas<br/>(3 particiones)")]
    T1 --> ST["Kafka Streams (VentasTopology)<br/>• Descarta JSON inválido<br/>• Filtra total ≤ 0<br/>• Detecta total > 100.000"]
    ST --> T2[("ventas.alertas<br/>(3 particiones)")]
    T2 --> AL["AlertaListener (@KafkaListener)"]
    AL --> Q1["GET /api/kafka/alertas"]

    FA["Frontend (notify: login, carrito, perfil, compra)"] -->|POST /api/kafka/eventos/actividad.usuario| KS
    KS --> T3[("actividad.usuario<br/>(3 particiones)")]
    T3 --> AL
    AL --> Q2["GET /api/kafka/actividad"]
```

- **Infraestructura KRaft ([`infra/docker-compose.yml`](infra/docker-compose.yml)):**
  - `kafka`: `apache/kafka:3.8.0` con `KAFKA_PROCESS_ROLES: broker,controller`, `KAFKA_NODE_ID: 1`, `KAFKA_CONTROLLER_QUORUM_VOTERS: 1@kafka:9093`, listener externo `PLAINTEXT://:9092`, listener interno `INTERNAL://:29092` y `KAFKA_AUTO_CREATE_TOPICS_ENABLE: "false"`.
  - `kafka-ui`: interfaz web en `http://localhost:8090` conectada a `kafka:29092` para administrar y monitorear brokers, tópicos, particiones y mensajes.
- **Microservicio `kafkaService` (`:8091`):**
  - **Gestión de tópicos ([`KafkaConfig.java`](backend/kafkaService/src/main/java/duoc/kafkaService/config/KafkaConfig.java)):** Define programáticamente los tópicos `ventas.registradas`, `ventas.alertas` y `actividad.usuario` (3 particiones, 1 réplica).
  - **Productor ([`EventoController.java`](backend/kafkaService/src/main/java/duoc/kafkaService/controller/EventoController.java)):** Expone `POST /api/kafka/eventos/{topic}` para `ventas.registradas` y `actividad.usuario`. El frontend publica eventos de compra ([`transactions.service.ts`](frontend/src/app/features/transactions/services/transactions.service.ts)) y actividad ([`notifications.service.ts`](frontend/src/app/features/notifications/services/notifications.service.ts)) en paralelo a RabbitMQ.
  - **Kafka Streams ([`VentasTopology.java`](backend/kafkaService/src/main/java/duoc/kafkaService/config/VentasTopology.java)):** Procesa el flujo `ventas.registradas`, descarta JSON malformados y ventas con montos/cantidades no válidas, y emite alertas `AlertaVenta` en `ventas.alertas` cuando `total` supera `app.umbral-venta-grande` (`100000`).
  - **Consumidores y consulta ([`AlertaListener.java`](backend/kafkaService/src/main/java/duoc/kafkaService/messaging/AlertaListener.java), [`ConsultaController.java`](backend/kafkaService/src/main/java/duoc/kafkaService/controller/ConsultaController.java)):** Consumen `ventas.alertas` (`groupId: kafka-service-alertas`) y `actividad.usuario` (`groupId: kafka-service-actividad`) registrando partición y offset en logs, y exponen `GET /api/kafka/alertas` y `GET /api/kafka/actividad`.

---

## 🗂️ Estructura del Proyecto

```text
fifas/
├── infra/
│   └── docker-compose.yml      # Apache Kafka 3.8.0 (KRaft) + Kafka UI
├── frontend/                   # Angular 21 SPA
│   ├── src/
│   │   ├── app/
│   │   │   ├── core/           # Guards, interceptors MSAL, layouts, modelos
│   │   │   ├── features/       # auth, home, catalog, custom-jersey, cart,
│   │   │   │                   # profile, transactions, notifications, support
│   │   │   └── share/          # Componentes y utilidades compartidas
│   │   └── environment/        # Configuración Azure Entra ID y API Gateway
│   ├── angular.json
│   ├── package.json
│   └── tsconfig.json
├── backend/
│   ├── bff/                    # Backend For Frontend – Validación JWT y proxy (:8089)
│   ├── usuarioService/         # Usuarios y perfiles (:8082)
│   ├── productoService/        # Catálogo y consumidor producto_queue (:8083)
│   ├── carritoService/         # Carrito de compras (:8084)
│   ├── rabbit-service/         # Topología RabbitMQ (exchanges/colas/DLQ) y productor (:8085)
│   ├── notificacionService/    # Notificaciones y consumidor notificaciones_queue (:8086)
│   ├── solicitudService/       # Órdenes/solicitudes y consumidor solicitudes_queue (:8087)
│   ├── soporteService/         # Soporte/chat y consumidor soporte_queue (:8088)
│   └── kafkaService/           # Productor, Kafka Streams, consumidores y tópicos KRaft (:8091)
└── start-mc2.sh                # Script de arranque para los JARs de la Instancia A (MC2)
```

---

## 🛠️ Tech Stack

| Capa | Tecnología |
|---|---|
| **Frontend** | Angular 21, TypeScript 5.9, TailwindCSS 4, RxJS 7.8 |
| **IDaaS / Seguridad** | Microsoft Entra ID (Azure AD), OAuth 2.0 / OIDC, MSAL Angular 6 + MSAL Browser 5, JWT |
| **API Manager** | Amazon API Gateway |
| **BFF** | Spring Boot 4.1, WebFlux (`WebClient`), OAuth2 Resource Server |
| **Microservicios** | Spring Boot 3.2.5, Spring Data JPA, Bean Validation |
| **Mensajería (Colas / DLQ)** | RabbitMQ, Spring AMQP (`eventos_exchange`, `eventos_dlx`, ACK/NACK manual) |
| **Streaming de Eventos** | Apache Kafka `3.8.0` (modo **KRaft**, sin ZooKeeper), Spring Kafka, Kafka Streams, Kafka UI |
| **Base de datos** | MySQL en AWS RDS (`fifas-db`) · H2 en memoria para tests |
| **Cloud & Contenedores** | AWS (API Gateway, EC2, VPC, RDS), Docker Compose |
| **Build & Testing** | JDK 17, Maven 3.9+ (`./mvnw`), Node.js ≥ 20, npm 11, Vitest 4, JUnit 5, Prettier |

---

## 🚀 Inicio Rápido

### Prerrequisitos

- **Docker** y **Docker Compose**
- **Node.js** ≥ 20 y **npm** ≥ 11
- **JDK 17** y **Maven** 3.9+ (o el wrapper `./mvnw` incluido en cada servicio)
- **MySQL** 8+ (o acceso a la instancia AWS RDS)
- **RabbitMQ** (instancia Docker / nodo en EC2)

### 1. Levantar Kafka (KRaft) y Kafka UI

```bash
docker compose -f infra/docker-compose.yml up -d
```

- **Broker Kafka KRaft:** `localhost:9092` (red interna Docker: `kafka:29092`, controlador KRaft: `:9093`)
- **Kafka UI:** `http://localhost:8090`

Para detener el entorno:

```bash
docker compose -f infra/docker-compose.yml down
```

### 2. Frontend

```bash
cd frontend
npm install
npm start
```

Disponible en `http://localhost:4200`.

### 3. Backend (BFF y Microservicios)

Cada componente se ejecuta de forma independiente:

```bash
cd backend/<servicio>
./mvnw spring-boot:run
```

Por ejemplo: `backend/bff`, `backend/rabbit-service`, `backend/kafkaService`, `backend/usuarioService`, `backend/productoService`, `backend/carritoService`, `backend/notificacionService`, `backend/solicitudService` y `backend/soporteService`.

#### Variables de entorno principales

| Variable | Descripción | Ejemplo / Valor por defecto |
|---|---|---|
| `*_DB_URL` | URL JDBC de MySQL/RDS por servicio | `jdbc:mysql://host:3306/fifas-db?...` |
| `*_DB_USERNAME` / `*_DB_PASSWORD` | Credenciales de base de datos | *(secreto)* |
| `AZURE_ISSUER_URI` | URI del emisor JWT (Entra ID) | `https://login.microsoftonline.com/{tenant}/v2.0` |
| `AZURE_API_AUDIENCE` | Client ID de la API en Entra ID | `4974cb3b-...` |
| `MC1_HOST`, `MC2_HOST`, `RABBIT_HOST`, `KAFKA_HOST` | Hosts de los servicios usados por el BFF | `http://172.31.x.x` (o `http://localhost` en local) |
| `SPRING_RABBITMQ_HOST` / `PORT` | Host y puerto AMQP de RabbitMQ | `localhost` / `5672` |
| `SPRING_RABBITMQ_USERNAME` / `PASSWORD` | Credenciales AMQP | *(secreto)* |
| `KAFKA_BOOTSTRAP` | Bootstrap server de Kafka KRaft | `localhost:9092` |

> Reemplaza los valores por defecto definidos en `application.properties` mediante variables de entorno antes de publicar o reutilizar credenciales.

### 4. Script de arranque en EC2

[`start-mc2.sh`](start-mc2.sh) levanta en paralelo los JAR compilados de `productoService`, `usuarioService` y `carritoService` en la Instancia A (`MC2`) conectados a AWS RDS.

---

## 🧪 Tests

### Frontend

```bash
cd frontend
npm test
```

Ejecuta las pruebas unitarias con **Vitest 4**.

### Backend

```bash
cd backend/<servicio>
./mvnw test
```

Ejecuta las pruebas **JUnit 5** usando **H2 en memoria** y mocks de seguridad/mensajería.

---

## 📡 Puertos por Servicio

| Servicio / Componente | Puerto |
|---|---|
| Frontend (Angular dev server) | `4200` |
| BFF (`bff`) | `8089` |
| `usuarioService` | `8082` |
| `productoService` | `8083` |
| `carritoService` | `8084` |
| `rabbit-service` (HTTP) | `8085` |
| `notificacionService` | `8086` |
| `solicitudService` | `8087` |
| `soporteService` | `8088` |
| `kafkaService` (HTTP) | `8091` |
| RabbitMQ AMQP | `5672` |
| RabbitMQ Panel | `15672` |
| Apache Kafka (KRaft `PLAINTEXT`) | `9092` |
| Apache Kafka (KRaft `INTERNAL` / `CONTROLLER`) | `29092` / `9093` |
| Kafka UI | `8090` (mapeado al `8080` del contenedor) |

---

## 👥 Equipo

Proyecto académico — **DUOC UC**.

---

## 📄 Licencia

Uso académico. Todos los derechos reservados.
