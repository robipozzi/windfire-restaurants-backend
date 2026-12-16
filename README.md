# Windfire Restaurants application backend

[![CI](https://github.com/robipozzi/windfire-restaurants-backend/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/robipozzi/windfire-restaurants-backend/actions/workflows/ci.yml)

## Table of Contents
- [Introduction](#introduction)
- [Requirements](#requirements)
- [Run](#run)
    - [Stop the application](#stop-the-application)
- [Deploy to Raspberry Pi](#deploy-to-raspberry-pi)
    - [Logging](#logging)
- [Continuous integration and dependency monitoring](#continuous-integration-and-dependency-monitoring)
- [How the application works](#how-the-application-works)
    - [Layered architecture](#layered-architecture)
    - [REST API](#rest-api)
    - [API documentation with Swagger UI / OpenAPI](#api-documentation-with-swagger-ui--openapi)
    - [Data persistence with MongoDB](#data-persistence-with-mongodb)
    - [Implementing OAuth2 Authentication with Keycloak](#implementing-oauth2-authentication-with-keycloak)
    - [TLS configuration](#tls-configuration)
    - [Keycloak client trust (outbound TLS)](#keycloak-client-trust-outbound-tls)
    - [Test the application](#test-the-application)

## Introduction
This repository holds the code for Windfire Restaurants application backend services. It also provides scripts to facilitate
the build, run and deployment of the application.

Windfire Restaurants Backend implements and exposes a REST service, based and developed on Spring Boot, that manages
restaurant records stored in MongoDB.

This version implements OAuth2 authorization (using Keycloak as the Authorization Server), uses a TLS certificate to encrypt
the traffic, and documents itself through a Swagger UI / OpenAPI endpoint.

The architecture of the application is depicted in the following picture.

![](img/oauth-with-Keycloak-TLS.png)

## Requirements
To build and run the application, following minimal software needs to be available on the machine:

* [Maven](https://maven.apache.org/install.html)
* Java 17: Any compliant JVM should work.
* Access to a MongoDB instance (the application is configured out of the box to connect to a MongoDB Atlas cluster, see
[Data persistence with MongoDB](#data-persistence-with-mongodb)).

## Run
Once requirements are met, one can build and run the application with the following:
1. `mvn install`
2. `java -jar target/windfire-restaurants-backend-0.0.1-SNAPSHOT.jar`

A convenient script **[build.sh](build.sh)** is provided to build the application from source code.

Another script **[start-windfire-restaurants-backend.sh](start-windfire-restaurants-backend.sh)** is provided to run the application, once it has been built. It interactively prompts for the Keycloak server host/port, the realm `KEYCLOAK_REALM` (default `windfire-dev`, the development realm on raspberry01, whose login stays on the LAN so a local UI can sign in), the expected token issuer `KEYCLOAK_ISSUER_URL` (default `https://<Keycloak host>:<port>` for `windfire-dev`, `https://auth.windfire.cc` for `windfire`, whose tokens carry the public hostname even when Keycloak is reached on `raspberry01:8443`), the allowed CORS origins (default `https://localhost,https://localhost:3000`, the local UI served by `./start.sh` and by the Vite dev server) and the MongoDB **dev** password (user `windfire-dev-app`), exports them as environment variables consumed by **[application.properties](src/main/resources/application.properties)**, and starts the JVM in the background. It stops early if the Windfire Keycloak Root CA certificate is missing, see [Keycloak client trust (outbound TLS)](#keycloak-client-trust-outbound-tls).

### Stop the application
**[stop-windfire-restaurants-backend.sh](stop-windfire-restaurants-backend.sh)** looks up the running `windfire-restaurants-backend` process, sends it a graceful `kill`, waits up to 10 seconds for it to shut down, and force-kills it (`kill -9`) if it hasn't stopped by then.

## Deploy to Raspberry Pi
The application can be fully built, packaged and deployed to a Raspberry Pi (`raspberry02`) as a supervised `systemd` service with a single command:

```bash
./deploy.sh
```

If `ansible_rsa` has a passphrase, every script here that runs Ansible loads it into a private `ssh-agent` through `runWithAnsibleSshKey` in [setenv.sh](setenv.sh). On macOS it uses Apple's `/usr/bin/ssh-add --apple-use-keychain`, so the passphrase is asked on the first run, saved in your login Keychain and read from there afterwards. Elsewhere it is asked on every run.

**[deploy.sh](deploy.sh)** orchestrates the whole chain:
1. Prompts for the target platform (currently only `1. Raspberry` is available).
2. Builds the application from source (`./build.sh 4`, i.e. `mvn clean install`).
3. Generates the TLS server certificate/key for the `raspberry` environment if not already present, via **[ssl/generate-ssl-cert.sh](ssl/generate-ssl-cert.sh)**.
4. Prompts once for the Keycloak host/port and the MongoDB **prod** password (user `windfire-prod-app`), and exports them as environment variables.
5. Runs the Ansible playbook (with `-K`: sudo on `raspberry02` requires `pi`'s password, typed at the `BECOME password` prompt) **[deployment/raspberry/windfire-restaurants.yaml](deployment/raspberry/windfire-restaurants.yaml)**, which:
   - checks that `/etc/windfire/ca` is `root:root 0755` and holds `WindfireKeycloakRootCA.crt` as a valid `root:root 0644` certificate, and stops before touching the running service otherwise. That shared folder is installed by `./configure-windfire-infra.sh --tags windfire_ca` in [windfire-raspberry](https://github.com/robipozzi/windfire-raspberry) from `~/opt/keycloak/ssl/truststore`: run it first. This playbook never copies a CA certificate;
   - stops any previously running `windfire-restaurants-backend` systemd service;
   - creates the `windfire-restaurants` system user and group the service runs as, instead of `pi`. The user has no login shell (`/usr/sbin/nologin`), no home directory and no supplementary groups, so it is not in `sudo`. `/home/pi` is `0700`, so the playbook adds a traverse-only ACL (`u:windfire-restaurants:--x`) on it to let the service user reach its application folder;
   - copies the application jar and launch scripts to `/home/pi/windfire-restaurants`, then makes the whole folder owned by `windfire-restaurants` (so the scripts there can no longer be run as `pi`);
   - gives the service its own copy of the TLS certificate (`0444`) and private key (`0400`) in `/home/pi/windfire-restaurants/ssl` (`0500`, owned by `windfire-restaurants`), and points Spring Boot at them through the env file (`SERVER_SSL_CERTIFICATE`, `SERVER_SSL_CERTIFICATEPRIVATEKEY`). The `keycloak` SSL bundle (`SPRING_SSL_BUNDLE_PEM_KEYCLOAK_TRUSTSTORE_CERTIFICATE`) points at the shared `/etc/windfire/ca/WindfireKeycloakRootCA.crt`, and the old per-service copy of that CA is removed from `ssl/`. It removes this application's old certificate and key from the shared `/home/pi/opt/windfire/ssl/{certs,keystore}` folders, and any legacy `keycloak.truststore.jks` from `/home/pi/opt/keycloak/ssl/truststore`;
   - templates the environment file (Keycloak host/port, the expected issuer `KEYCLOAK_ISSUER_URL` from `keycloak_issuer_url` (the public hostname, or the LAN address while Windfire is LAN-only), the CORS origins from the `cors_allowed_origins` list, joined with commas, and the prod `MONGODB_HOST`/`MONGODB_USER` from `config.yml`) and a `windfire-restaurants-backend.service` systemd unit (**[templates/windfire-restaurants-backend.service.j2](deployment/raspberry/templates/windfire-restaurants-backend.service.j2)**, **[templates/windfire-restaurants-backend.env.j2](deployment/raspberry/templates/windfire-restaurants-backend.env.j2)**). The unit runs as `User=windfire-restaurants` / `Group=windfire-restaurants` and is sandboxed: the filesystem and `/home` are read-only except the application's `logs/` directory (`ProtectHome` is `read-only`, not `yes`, because the application folder is under `/home/pi`), `/tmp` and `/dev` are private, the service has no capabilities and cannot gain privileges, and only `AF_INET`/`AF_INET6`/`AF_UNIX` sockets are allowed. The env file also sets `LOGGING_FILE_NAME`, so the application writes and rotates its own log file, while the unit sends the console output to journald (see [Logging](#logging)). `MemoryDenyWriteExecute` is deliberately left out because the JVM's JIT compiler needs writable+executable memory;
   - encrypts the MongoDB password at rest on the Pi using `systemd-creds`, so it never sits in plaintext on disk, and wires it into the service via `LoadCredentialEncrypted`;
   - reloads `systemd`, starts and enables the service, and finally verifies the application is listening on port `8081`.

Deployment configuration (remote paths, users, file names, etc.) lives in **[deployment/raspberry/conf/config.yml](deployment/raspberry/conf/config.yml)**.

To remove the application from the Pi, run the companion uninstall playbook:
```bash
ansible-playbook -K deployment/raspberry/windfire-restaurants-uninstall.yaml
```
which stops and disables the systemd service, removes its unit file, deletes the deployed application directory (`/home/pi/windfire-restaurants`, including its logs and TLS copy), then removes the traverse ACL entry on `/home/pi` and the `windfire-restaurants` user and group. The `pi` user and the shared CA certificates in `/etc/windfire/ca` (owned by windfire-raspberry) are left in place.

### Logging
- **Levels**: `com.rpozzi.windfire` logs at `info` by default (**[application.properties](src/main/resources/application.properties)**), so the Raspberry deployment, which runs with no Spring profile, does not log at debug. The `dev` profile (**[application-dev.properties](src/main/resources/application-dev.properties)**) switches it to `debug`.
- **Log file on the Pi**: `/home/pi/windfire-restaurants/logs/windfire-restaurants-backend.log` (owned by `windfire-restaurants`, so read it as `pi` with `sudo`), written by Spring Boot itself because the env file sets `LOGGING_FILE_NAME`. Spring Boot rotates it: a new file every 10 MB (`logging.logback.rollingpolicy.max-file-size`), archives gzipped in the same `logs/` directory, kept for 7 days (`max-history`) and capped at 100 MB in total (`total-size-cap`). The playbook makes `logs/` owned by the service user so the application can write there.
- **Console output**: the systemd unit sends stdout/stderr to journald (`StandardOutput=journal`), which rotates on its own. Read it with `journalctl -u windfire-restaurants-backend` (add `-f` to follow).
- **Local runs**: `logging.file.name` is not set, so Spring Boot writes no log file and logs to the console only.

## Continuous integration and dependency monitoring
**[ci.yml](.github/workflows/ci.yml)** runs on every pull request and every push to `main`, every Monday at 06:30 UTC, and on demand (**Actions > CI > Run workflow**). It has two jobs:
- **Build and test (Java 17)** runs `./mvnw -B verify`.
- **Vulnerability audit** scans the dependencies with [OSV-Scanner](https://google.github.io/osv-scanner/), described below.

The badge at the top of this page shows the result for `main`; because the repository is private, it only renders for viewers who have access to it.

### Vulnerability audit
OSV-Scanner resolves the full dependency tree of **[pom.xml](pom.xml)** itself, including the versions managed by the Spring Boot parent and all transitive dependencies, and checks them against the [OSV](https://osv.dev) database. It does not depend on GitHub's dependency graph.
- The job **fails on high or critical findings**: CVSS score 7.0 or higher, or an advisory rated `HIGH`/`CRITICAL` when it has no score. Findings below high only produce a warning.
- The weekly run exists because new vulnerabilities are published without any change to the code, so a red run on Monday may need no commit to explain it. Enable GitHub's notifications for failed workflows to see it.
- To read the results, open the failed run and the **Fail on high or critical findings** step: it lists every finding with its package, version, advisory IDs and CVSS score.

To run the same scan locally:
```bash
osv-scanner scan source -L pom.xml
```

When a finding cannot be fixed by a dependency bump (for example a version property in **[pom.xml](pom.xml)**) and does not apply here, ignore it with an entry in `osv-scanner.toml` next to `pom.xml`. Always give a reason and an expiry date, so it is looked at again:
```toml
[[IgnoredVulns]]
id = "GHSA-xxxx-xxxx-xxxx"
effectiveUntil = 2027-01-31
reason = "Why it does not apply to this application"
```

### Dependabot

**[dependabot.yml](.github/dependabot.yml)** checks Maven dependencies and GitHub Actions weekly. Minor and patch updates are grouped into one pull request per ecosystem, with at most 5 open pull requests per ecosystem.

To read Dependabot alerts, open the repository's **Security > Dependabot** tab, or run:
```bash
gh api repos/robipozzi/windfire-restaurants-backend/dependabot/alerts
```

**An empty alert list does not mean the dependencies are free of known vulnerabilities:** alerts only cover the direct entries of **[pom.xml](pom.xml)**. GitHub does not see the versions managed by the Spring Boot parent, or any transitive dependency. The [vulnerability audit](#vulnerability-audit) covers those.

## How the application works

### Layered architecture
Each domain (e.g. restaurants) is organized in a small DAO / business-service layering, built on top of generic base classes:
- **[IDao](src/main/java/com/rpozzi/windfire/common/dao/IDao.java)** / **[ADao](src/main/java/com/rpozzi/windfire/common/dao/ADao.java)**: generic CRUD contract (`findAll`, `findById`, `save`, `deleteById`) that concrete DAOs implement.
- **[RestaurantDao](src/main/java/com/rpozzi/windfire/restaurants/entities/RestaurantDao.java)**: implements `ADao<Restaurant>` by delegating to **[IRestaurantRepository](src/main/java/com/rpozzi/windfire/restaurants/entities/IRestaurantRepository.java)**, a Spring Data `MongoRepository`.
- **[IBusinessService](src/main/java/com/rpozzi/windfire/common/service/IBusinessService.java)** / **[ABusinessService](src/main/java/com/rpozzi/windfire/common/service/ABusinessService.java)**: generic base business-service holding a reference to the DAO.
- **[RestaurantService](src/main/java/com/rpozzi/windfire/restaurants/service/RestaurantService.java)**: extends `ABusinessService<Restaurant>` and exposes the restaurant-specific business operations used by the REST controller.
- **[RestaurantRESTService](src/main/java/com/rpozzi/windfire/restaurants/service/RestaurantRESTService.java)**: the `@RestController` that exposes the operations over HTTP.

The **[Restaurant](src/main/java/com/rpozzi/windfire/restaurants/entities/Restaurant.java)** entity (with an embedded **[Address](src/main/java/com/rpozzi/windfire/restaurants/entities/Address.java)**) is persisted as a `restaurants` MongoDB document.

### REST API
The application implements a REST service, using Spring Boot construct, i.e. simply tagging a class as **@RestController**, as
it can be seen in **[RestaurantRESTService](src/main/java/com/rpozzi/windfire/restaurants/service/RestaurantRESTService.java)** here following (Swagger/OpenAPI annotations omitted for brevity, see [API documentation with Swagger UI / OpenAPI](#api-documentation-with-swagger-ui--openapi))

```java
@RestController
@Tag(name = "Restaurants", description = "Operations for managing restaurants")
public class RestaurantRESTService {
	@Autowired
	private RestaurantService restaurantService;

	@GetMapping("/restaurants")
	@CrossOrigin
	public Iterable<Restaurant> findAllRestaurants() {
		return restaurantService.findAllRestaurants();
	}

	@GetMapping("/restaurants/{id}")
	@CrossOrigin
	public Restaurant findRestaurantById(@PathVariable String id) {
		return restaurantService.findRestaurantById(id);
	}

	@PostMapping("/restaurants")
	@CrossOrigin
	public Restaurant addRestaurant(@RequestBody Restaurant restaurant) {
		return restaurantService.addRestaurant(restaurant);
	}

	@DeleteMapping("/restaurants/{id}")
	@CrossOrigin
	public void removeRestaurant(@PathVariable String id) {
		Restaurant restaurant = new Restaurant();
		restaurant.setId(id);
		restaurantService.removeRestaurant(restaurant);
	}

}
```

| Method | Path | Description |
|---|---|---|
| GET | `/restaurants` | Returns the list of all restaurants |
| GET | `/restaurants/{id}` | Returns a single restaurant identified by its ID |
| POST | `/restaurants` | Adds a new restaurant to the database |
| PUT | `/restaurants/{id}` | Replaces all the fields of an existing restaurant (404 if the ID is unknown) |
| DELETE | `/restaurants/{id}` | Removes a restaurant from the database by its ID |

As said in the introduction, the code for this application is based on:
- **Maven**: here is the **[POM](pom.xml)** that defines project configuration; the library dependencies section is reported here below

```xml
<dependencies>
	<dependency>
		<groupId>org.springframework.boot</groupId>
		<artifactId>spring-boot-starter-webmvc</artifactId>
	</dependency>
	<!-- ############# START - ENABLE OAUTH2 SECURITY ############# -->
	<dependency>
		<groupId>org.springframework.boot</groupId>
		<artifactId>spring-boot-starter-security-oauth2-resource-server</artifactId>
	</dependency>
	<!-- RestTemplateBuilder, used by the JwtDecoder to call Keycloak with the "keycloak" SSL bundle -->
	<dependency>
		<groupId>org.springframework.boot</groupId>
		<artifactId>spring-boot-starter-restclient</artifactId>
	</dependency>
	<!-- ############# END - ENABLE OAUTH2 SECURITY ############# -->
	<dependency>
		<groupId>org.springframework.boot</groupId>
		<artifactId>spring-boot-starter-data-mongodb</artifactId>
	</dependency>
	<dependency>
		<groupId>org.springframework.boot</groupId>
		<artifactId>spring-boot-starter-actuator</artifactId>
	</dependency>
	<dependency>
		<groupId>org.springframework.boot</groupId>
		<artifactId>spring-boot-starter-webmvc-test</artifactId>
		<scope>test</scope>
	</dependency>
	<dependency>
		<groupId>org.springframework.boot</groupId>
		<artifactId>spring-boot-starter-security-oauth2-resource-server-test</artifactId>
		<scope>test</scope>
	</dependency>
	<!-- ############# START - SWAGGER UI / OPENAPI ############# -->
	<dependency>
		<groupId>org.springdoc</groupId>
		<artifactId>springdoc-openapi-starter-webmvc-ui</artifactId>
	</dependency>
	<!-- ############# END - SWAGGER UI / OPENAPI ############# -->
</dependencies>
```

- **Spring Boot 4.1.2**: the usage of Spring Boot framework v4.1.2, with all its implicit dependencies, is declared in the same **[POM](pom.xml)**; as any Spring Boot application, it has a specific configuration file called **[application.properties](src/main/resources/application.properties)**

```xml
<parent>
	<groupId>org.springframework.boot</groupId>
	<artifactId>spring-boot-starter-parent</artifactId>
	<version>4.1.2</version>
	<relativePath/> <!-- lookup parent from repository -->
</parent>
```

- **OAuth2 specific dependencies**: this dependency enables the application to behave as an OAuth2 Resource Server (which is a
specific role in OAuth2 protocol, as specified in *https://datatracker.ietf.org/doc/html/rfc6749#section-1.1*); OAuth2 behavior
is injected as Spring dependencies, as it can be seen in the **[POM](pom.xml)** dependencies section.

Every Spring Boot application needs to have a main class annotated as **@SpringBootApplication**; our application main class is
**[WindfireApplication](src/main/java/com/rpozzi/windfire/application/WindfireApplication.java)**, whose code is reported here below for reference

```java
@SpringBootApplication
@ComponentScan(basePackages = "com.rpozzi.windfire")
public class WindfireApplication {
	private static final Logger logger = LoggerFactory.getLogger(WindfireApplication.class);

	public static void main(String[] args) {
		SpringApplication.run(WindfireApplication.class, args);
	}

	@Bean
	CommandLineRunner commandLineRunner(ApplicationContext ctx) {
		return args -> {
			logger.info("Application " + ctx.getId() + " started !!!");
		};
	}

}
```

### API documentation with Swagger UI / OpenAPI
The REST API is self-documented via [springdoc-openapi](https://springdoc.org/), configured in **[OpenApiConfig](src/main/java/com/rpozzi/windfire/config/OpenApiConfig.java)** (API title/description and a `bearerAuth` HTTP Bearer/JWT security scheme) and exposed through the paths configured in **[application.properties](src/main/resources/application.properties)**:

```
springdoc.api-docs.path=/v3/api-docs
springdoc.swagger-ui.path=/swagger-ui.html
springdoc.swagger-ui.operationsSorter=method
```

Swagger UI and the OpenAPI document are **off by default**: `springdoc.api-docs.enabled`, `springdoc.swagger-ui.enabled` and `windfire.swagger.public` are `false` in **[application.properties](src/main/resources/application.properties)**, so the Raspberry deployment, which runs with no Spring profile, does not serve them. The `dev` profile in **[application-dev.properties](src/main/resources/application-dev.properties)** turns them on, and `start-windfire-restaurants-backend.sh` starts the application with `--spring.profiles.active=dev`.

With the `dev` profile, the interactive Swagger UI is available at `/swagger-ui.html` and the raw OpenAPI document at `/v3/api-docs`. Because `windfire.swagger.public=true`, **[SecurityConfig](src/main/java/com/rpozzi/windfire/security/SecurityConfig.java)** lets both paths through without an OAuth2 Bearer token, while every other endpoint (e.g. `/restaurants`) still requires authentication - Swagger UI lets you supply a Bearer token via the "Authorize" button to call those protected endpoints interactively.

### Data persistence with MongoDB
Restaurants are persisted in MongoDB using Spring Data MongoDB. **[Restaurant](src/main/java/com/rpozzi/windfire/restaurants/entities/Restaurant.java)** is annotated as a `@Document("restaurants")`, and **[IRestaurantRepository](src/main/java/com/rpozzi/windfire/restaurants/entities/IRestaurantRepository.java)** extends Spring Data's `MongoRepository<Restaurant, String>` to get CRUD operations for free; **[RestaurantDao](src/main/java/com/rpozzi/windfire/restaurants/entities/RestaurantDao.java)** wraps that repository behind the generic `IDao` contract described in [Layered architecture](#layered-architecture).

Dev and prod use **two separate MongoDB Atlas clusters**, each with its own database user. The database (`restaurants`) and the collection (`restaurants`) are the same in both:

| Environment | Started by | Atlas host | User | Where host/user come from |
|---|---|---|---|---|
| dev | [start-windfire-restaurants-backend.sh](start-windfire-restaurants-backend.sh) (`dev` profile) | `windfire-dev.dx6zesz.mongodb.net` (project `windfire-dev`) | `windfire-dev-app` | [application-dev.properties](src/main/resources/application-dev.properties) |
| prod | [deploy.sh](deploy.sh) → systemd on `raspberry02` (no profile) | `windfire.rxdd4.mongodb.net` | `windfire-prod-app` | `mongodb_host` / `mongodb_user` in [config.yml](deployment/raspberry/conf/config.yml), templated as `MONGODB_HOST` / `MONGODB_USER` into the service environment file |

The connection string is built in **[application.properties](src/main/resources/application.properties)** from those parts:

```
windfire.mongodb.host=${MONGODB_HOST}
windfire.mongodb.user=${MONGODB_USER}
spring.mongodb.database=restaurants
spring.mongodb.uri=mongodb+srv://${windfire.mongodb.user}:${MONGODB_PASSWORD}@${windfire.mongodb.host}/${spring.mongodb.database}
```

The same jar is promoted from dev to prod unchanged: only the host, user and password differ.

- **Host and user** have no default in `application.properties`. A run that has neither the `dev` profile nor the
  `MONGODB_HOST`/`MONGODB_USER` variables cannot resolve them, so it fails instead of silently connecting to the
  other environment's database.
- **The password** (`MONGODB_PASSWORD`) is never committed. Locally, [start-windfire-restaurants-backend.sh](start-windfire-restaurants-backend.sh) prompts for the **dev** password. On Raspberry, [deploy.sh](deploy.sh) prompts for the **prod** password, and the playbook stores it as an encrypted systemd credential (see [Deploy to Raspberry Pi](#deploy-to-raspberry-pi)).
- The `dev` profile sets only `windfire.mongodb.host`/`user`, never `spring.mongodb.uri`. The context tests run
  with profiles `{test, dev}` and must keep the localhost URI of `application-test.properties`, which
  `MongoDevProfileTest` checks.

The dev cluster holds a random sample of production restaurants, copied once when it was created. It is not kept in sync with prod.

### Implementing OAuth2 Authentication with Keycloak
Keycloak is an Open Source Identity and Access Management technology that allows to add authentication mechanisms to applications, securing them with minimum effort.

Keycloak provides user federation, strong authentication, user management, fine-grained authorization, and more.

To setup, configure and run a Keycloak server as an OAuth2 Authorization Server refer to the following article *[Building robust APIs: a comprehensive guide to OAuth2 and TLS integration in REST services — Part 2](https://medium.com/@robertopozzi/building-robust-apis-a-comprehensive-guide-to-oauth2-and-ssl-integration-in-rest-services-part-2-44213d2e3e62)*.

Once Keycloak is up and running, the **spring.security.oauth2.resourceserver.jwt.issuer-uri** and **jwk-set-uri** properties in **[application.properties](src/main/resources/application.properties)** point the application at it:

```
### Security configuration
spring.security.oauth2.resourceserver.jwt.issuer-uri=${KEYCLOAK_ISSUER_URL:https://${KEYCLOAK_SERVER}:${KEYCLOAK_SERVER_PORT}}/realms/${KEYCLOAK_REALM:windfire}
spring.security.oauth2.resourceserver.jwt.jwk-set-uri=https://${KEYCLOAK_SERVER}:${KEYCLOAK_SERVER_PORT}/realms/${KEYCLOAK_REALM:windfire}/protocol/openid-connect/certs
```

The signing keys are always fetched from the LAN JWKS endpoint, with no OIDC discovery. The issuer is only compared
with the token `iss` claim and is never contacted, so it can be Keycloak's public hostname: set `KEYCLOAK_ISSUER_URL` to Keycloak's base URL as it appears in tokens,
without `/realms/windfire` (e.g. `https://auth.windfire.cc`, the same value as the auth server's `KEYCLOAK_ISSUER_URL`;
`keycloak_issuer_url` in [config.yml](deployment/raspberry/conf/config.yml) when deployed). By default it is the LAN address.
When deployed, `keycloak_issuer_url` is `keycloak_public_issuer_url`, except while Windfire is LAN-only: windfire-raspberry's
`switch-windfire-exposure.sh lan` records that on the Pi (`/etc/ansible/facts.d/windfire.fact`, read as
`ansible_local.windfire.exposure`), and a deploy then uses the LAN address `https://<KEYCLOAK_SERVER>:<KEYCLOAK_SERVER_PORT>`.
`KEYCLOAK_REALM` (default `windfire`) selects the realm of both URLs: the local start script uses `windfire-dev`, whose login and issuer stay on the LAN (`https://raspberry01:8443/realms/windfire-dev`).

Access control is centralized in **[SecurityConfig](src/main/java/com/rpozzi/windfire/security/SecurityConfig.java)**: it whitelists the Swagger UI/OpenAPI paths and requires an authenticated (JWT Bearer) request for everything else.

```java
@Configuration
@EnableWebSecurity
public class SecurityConfig {

	@Autowired
    private CustomAuthenticationEntryPoint authenticationEntryPoint;

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
		http.authorizeHttpRequests((authorize) -> authorize
				.requestMatchers("/swagger-ui/**", "/v3/api-docs/**", "/swagger-ui.html").permitAll()
				.anyRequest().authenticated())
			.oauth2ResourceServer((oauth2) -> oauth2.jwt(Customizer.withDefaults())
			.authenticationEntryPoint(authenticationEntryPoint)
		);
		return http.build();
	}

}
```

This is really all is needed when using Spring Boot, everything is automatically wired up and the REST service is now protected under OAuth2 authentication;

Let's do a small step forward and implement a simple error handling, returning a specific messages to a REST client, in case the client is not authenticated. To implement such behavior, a custom *AuthenticationEntryPoint* (it is an interface provided by Spring Security framework) needs to be implemented. The following code (implemented in  **[CustomAuthenticationEntryPoint](src/main/java/com/rpozzi/windfire/security/CustomAuthenticationEntryPoint.java)**) is quite straightforward, it just returns a JSON formatted response with an appropriate error message.

```java
@Component
public class CustomAuthenticationEntryPoint implements AuthenticationEntryPoint {

	private final ObjectMapper objectMapper;

    public CustomAuthenticationEntryPoint(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response, AuthenticationException authException) throws IOException, ServletException {
        String errorType = "unauthorized";
        String errorMessage = "";
    	response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);

        if (authException.getClass().getSimpleName().equals("InsufficientAuthenticationException")) {
			errorMessage = "No Bearer token provided";
		} else if (authException.getClass().getSimpleName().equals("InvalidBearerTokenException")) {
			errorMessage = "Invalid Bearer token provided";
		}
        
        Map<String, String> errorResponse = new HashMap<>();
        errorResponse.put("error", errorType);
        errorResponse.put("message", errorMessage);

        objectMapper.writeValue(response.getWriter(), errorResponse);
    }

}
```

### TLS configuration
Enabling TLS on a Spring Boot REST service with a certificate signed by a Certificate Authority (CA) involves a few steps, refer to the following article *[Building robust APIs: a comprehensive guide to OAuth2 and TLS integration in REST services - Part 3](https://medium.com/@robertopozzi/building-robust-apis-a-comprehensive-guide-to-oauth2-and-ssl-integration-in-rest-services-part-2-44213d2e3e62)* for step by step instructions.

The server certificate is signed by a self-signed Windfire Root Certification Authority, generated once via the sibling **[windfire-security/ssl/createRootCA.sh](https://github.com/robipozzi/windfire-security/blob/main/ssl/createRootCA.sh)** script, which places the Root CA certificate in `$HOME/opt/windfire/ssl/truststore` and its private key in `$HOME/opt/windfire/ssl/keystore`.

A convenient script **[generate-ssl-cert.sh](ssl/generate-ssl-cert.sh)** is provided to generate the TLS certificate and private key needed to encrypt the traffic, signed by that Root CA. Running it prompts for:
- the target environment, either `localhost` or `raspberry` (each mapped to its own CN/SAN and its own output folders)
- the certificate file name, defaulting to `windfire-restaurants-backend.crt`
- the key file name, defaulting to `windfire-restaurants-backend.key`
- the Root CA certificate name, defaulting to `WindfireRootCA.crt` (its private key is expected alongside it, in the keystore folder, with the same base name and a `.key` extension)

Any required output folder that does not exist yet is created automatically as a pre-flight check. Generated files are stored as follows:

| Environment | Certificate folder | Key folder |
|---|---|---|
| localhost | `$HOME/opt/windfire/ssl/certs` | `$HOME/opt/windfire/ssl/keystore` |
| raspberry | `$HOME/opt/windfire/ssl/certs/raspberry` | `$HOME/opt/windfire/ssl/keystore/raspberry` |

Appropriate configuration parameters for TLS need to set in **[application.properties](src/main/resources/application.properties)**, as follows:

```
### SSL configuration
### PEM certificate configuration - certificate and key generated by ssl/generate-ssl-cert.sh,
### signed by the Windfire Root CA (see windfire-security/ssl/createRootCA.sh)
# The path to the certificate
server.ssl.certificate=file:${HOME_DIR}/opt/windfire/ssl/certs/windfire-restaurants-backend.crt
# The path to the certificate's private key
server.ssl.certificate-private-key=file:${HOME_DIR}/opt/windfire/ssl/keystore/windfire-restaurants-backend.key
```

### Keycloak client trust (outbound TLS)
The TLS configuration described just above is *inbound*: it lets clients trust this application's own
certificate. Keycloak is HTTPS-only, serving `https://raspberry01:8443` with a certificate signed by the
dedicated **Windfire Keycloak Root CA** (set up by
[windfire-security/keycloak/security/setupTLS.sh](https://github.com/robipozzi/windfire-security/blob/main/keycloak/security/setupTLS.sh),
independent of the Windfire Root CA used for this application's own certificate), so the application also
needs *outbound* trust: when it fetches Keycloak's JWKS to validate incoming JWTs, it has
to trust the Windfire Keycloak Root CA.

This trust is scoped to Keycloak only, via a Spring Boot PEM SSL bundle named `keycloak`, declared in
**[application.properties](src/main/resources/application.properties)**:

```
spring.ssl.bundle.pem.keycloak.truststore.certificate=file:${HOME_DIR}/opt/keycloak/ssl/truststore/WindfireKeycloakRootCA.crt
```

The `JwtDecoder` bean in **[SecurityConfig.java](src/main/java/com/rpozzi/windfire/security/SecurityConfig.java)**
builds its `RestTemplate` with `RestTemplateBuilder.sslBundle(...)` on that bundle and passes it to
`NimbusJwtDecoder.withJwkSetUri(...)`, so the JWKS fetch trusts the
Windfire Keycloak Root CA. Nothing else uses the bundle: the JVM default trust (the JDK `cacerts`) is left
untouched, so MongoDB Atlas, whose certificate is signed by a public CA, and any other outbound TLS
connection keep working as before. **[MongoTlsTrustTest](src/test/java/com/rpozzi/windfire/config/MongoTlsTrustTest.java)**
checks that the Mongo client never gets a custom `SSLContext`.

There is no JKS truststore, no truststore password and no `-Djavax.net.ssl.trustStore*` JVM flag. The only
prerequisite is the CA certificate itself at `~/opt/keycloak/ssl/truststore/WindfireKeycloakRootCA.crt`
(`$DEFAULT_KEYCLOAK_TRUSTSTORE_DIR/$DEFAULT_KEYCLOAK_ROOT_CA_CERTIFICATE` in **[setenv.sh](setenv.sh)**),
created by `windfire-security/keycloak/security/setupTLS.sh`.
**[start-windfire-restaurants-backend.sh](start-windfire-restaurants-backend.sh)** stops early if it is missing.
When Keycloak's CA changes, replace the file and restart the application. When
[deployed to Raspberry Pi](#deploy-to-raspberry-pi), the env file points the `keycloak` bundle
(`SPRING_SSL_BUNDLE_PEM_KEYCLOAK_TRUSTSTORE_CERTIFICATE`) at the shared, root-owned
`/etc/windfire/ca/WindfireKeycloakRootCA.crt`, installed on every Pi by `./configure-windfire-infra.sh --tags windfire_ca` in
[windfire-raspberry](https://github.com/robipozzi/windfire-raspberry): to rotate the CA there, run that script, then
redeploy (or restart) the application. The playbook stops early if the file is missing or not `root:root 0644`.

**Keycloak hostname:** Keycloak's server certificate only has `raspberry01` as Subject Alternative Name, so
the Keycloak host given to the run/deploy scripts (`KEYCLOAK_SERVER`) must be exactly `raspberry01`, not an
IP address or another name. The issuer Keycloak advertises (by default `https://raspberry01:8443/realms/windfire`)
must match `spring.security.oauth2.resourceserver.jwt.issuer-uri`, since Spring checks the token `iss` claim against it.
If Keycloak advertises a public hostname, set `KEYCLOAK_ISSUER_URL` to that base URL (without `/realms/windfire`). The JWKS is still fetched from `raspberry01`.

### Test the application
**[run-tests.sh](run-tests.sh)** runs the whole test suite. For every test it prints what the test is, what it
does and whether it passed, then a summary per area with pass/fail/skip counts and the list of failures.

```
./run-tests.sh                  # asks for the environment (dev/prod), then JUnit + live tests on it
./run-tests.sh --only Security  # only the JUnit classes whose name contains "Security"
./run-tests.sh --e2e            # JUnit tests, then the live end-to-end tests (asks for the environment)
./run-tests.sh --e2e-only       # only the live end-to-end tests (asks for the environment)
./run-tests.sh --env dev        # JUnit tests, then the live tests on a local backend (before deploying)
./run-tests.sh --env prod       # JUnit tests, then the live tests on the Raspberry deployment (type "prod" to confirm)
```

`--env` chooses the environment the live tests run against (it implies `--e2e`). Without it the script asks;
without a terminal (CI, pipes) a run with no options runs the JUnit tests only, and `--e2e` targets `dev`.
`prod` asks you to type `prod` before any test runs (see below).

| | `dev` | `prod` |
|---|---|---|
| Backend | `https://localhost:8081`, `dev` profile, **started and stopped by the script** | `https://raspberry02:8081` (deployed, no Spring profile) |
| Keycloak realm (`WF_REALM`) | `windfire-dev` (development realm) | `windfire` (production realm) |
| Token issuer expected | `https://raspberry01:8443/realms/windfire-dev` (LAN URL) | `https://auth.windfire.cc/realms/windfire` (public hostname) |
| CORS origin tested | `https://localhost` | `https://raspberry01:8445` |
| Swagger | API docs and Swagger UI must be public | must require a token |

On `dev`, if a backend already answers on `https://localhost:8081` it is used and left running. Otherwise the script
packages `target/windfire-restaurants-backend-0.0.1-SNAPSHOT.jar` if it is missing or older than the sources,
starts it in background with the same settings as
[start-windfire-restaurants-backend.sh](start-windfire-restaurants-backend.sh) (log in
`target/test-results/backend.log`), waits until it answers and, when the live tests end (or fail, or are
interrupted), stops **only the process it started**. Its settings:
- `WF_MONGODB_PASSWORD` - MongoDB dev password, prompted if unset and a terminal is attached
- `WF_KEYCLOAK_HOST` / `WF_KEYCLOAK_PORT` - Keycloak the backend trusts (default `raspberry01:8443`)
- `WF_REALM` - realm the backend trusts and the tests log in to (default `windfire-dev`)
- `WF_KEYCLOAK_ISSUER_URL` - Keycloak base URL in the token `iss`, without `/realms/<realm>` (default for dev
  `https://WF_KEYCLOAK_HOST:WF_KEYCLOAK_PORT`, the LAN URL `windfire-dev` is pinned to; for prod `https://auth.windfire.cc`).
  It sets the dev backend's `KEYCLOAK_ISSUER_URL` and the issuer the e2e tests expect
- `WF_BACKEND_START_TIMEOUT` - seconds to wait for it to answer (default 120)
- `--no-start` never starts it (fails if none is running); `--keep-backend` leaves it running after the tests.

The Keycloak server and the Windfire Root CA are the same for every environment; only the realm differs (`windfire-dev` for dev, `windfire` for prod). If the backend cannot be reached, the
first test fails with the reason and the remaining live tests are skipped.

Exit code is 0 when everything passed, 1 when a test failed and 2 when the tests could not run (missing tool,
build error). The per-test results are written to `target/test-results/results.tsv` and the full Maven output to
`target/test-results/maven.log`.

The JUnit tests (`mvn test` runs them too) are organised in three layers:
- **unit** - plain JUnit/Mockito: Keycloak role mapping, JWT validation (issuer, audience, expiry), the 401 body,
  field constraints of `Restaurant`/`Address`, the business service and the DAO (with a mocked MongoDB repository).
- **web** - `@WebMvcTest` with the real `SecurityConfig`: authentication, reader/writer authorization, CORS,
  Swagger access, REST status codes and request validation.
- **context** - the full application with only Keycloak and MongoDB mocked: wiring, `/actuator/health`, and
  Swagger with and without the `dev` profile.

Each test declares its description with `@DisplayName` and `@Does` (see
[testsupport](src/test/java/com/rpozzi/windfire/testsupport)).

The live end-to-end tests in **[e2e-tests.sh](test/e2e-tests.sh)** call the running backend, Keycloak and, through
the backend, MongoDB:
- **TLS & health** - the server certificate is trusted by the Windfire Root CA; `/actuator/health` is public and `UP`
  (its status includes the backend's MongoDB health check).
- **Keycloak & authentication** - missing or garbage tokens get 401; Keycloak rejects a wrong password; reader and
  writer logins work, and their tokens carry what the API checks (`iss`, the `windfire-restaurants-api` audience,
  the client role). When a claim is missing, the failure says what to fix in Keycloak.
- **Authorization** - reader and writer can list, a reader cannot create, a user without API roles gets 403.
  The Keycloak users are `windfire-reader` (reader), `windfire-writer` (writer) and `windfire-norole` (no API role);
  override them with `WF_READER_USER`, `WF_WRITER_USER` and `WF_NOROLE_USER`.
- **MongoDB round trip** - a restaurant with every field filled is created, read back field by field and found in the
  list; a client-supplied `id` cannot overwrite it; an invalid body is rejected and not stored; a reader cannot update
  or delete it; the writer updates it, then deletes it and it is gone (404, not in the list); unknown ids answer 404
  for GET, PUT and DELETE.
- **CORS & Swagger** - allowed/unknown origin preflights; Swagger private on `prod`, public on `dev`.

They are configured with `WF_*` environment variables (see the header of the script), whose defaults depend on the
chosen environment; any of them (e.g. `WF_BASE_URL`) can be set to override it. Passwords and the client secret that
are not set are prompted for.

**Keycloak client for the e2e tests.**
The tests log in with the Resource Owner Password grant (`grant_type=password`). They use their own Keycloak client,
**`windfire-restaurants`**, and not `windfire`. `windfire` is the React SPA's public client: it uses Authorization Code + PKCE
and has **Direct access grants Off**, so password logins on it are refused with `unauthorized_client`. Turning that
setting back on would allow password logins on a public browser client again. `windfire-restaurants` already exists
in realm `windfire` (it was a public client nothing used); it is made confidential for the tests. The same client must
also exist in realm `windfire-dev`, configured the same way, for the dev runs; each realm has its own secret. Configure it as follows:

| Setting | Value |
|---|---|
| Client type | OpenID Connect |
| Client authentication | **On** (confidential: knowing the client id is not enough to use the password grant) |
| Standard flow / Implicit / Service accounts / Device | Off |
| Direct access grants | **On** |
| Redirect URIs / Web origins | empty |

- **Audience**: *Client scopes → windfire-restaurants-dedicated → Add mapper → By configuration → Audience*, with Included
  Client Audience = `windfire-restaurants-api` and Add to access token = On. If `windfire` gets the audience from a
  shared client scope, assign that scope instead. Without it the tests fail with "aud lacks windfire-restaurants-api".
- **Roles**: nothing to add. `resource_access.windfire-restaurants-api.roles` comes from the users' role mappings,
  through the default `roles` client scope.
- **Secret**: copy it from the *Credentials* tab and pass it as **`WF_CLIENT_SECRET`** (the secret of the realm under test), or type it when prompted.
  Never store it in the repository.

To use another client, set `WF_CLIENT_ID` (and `WF_CLIENT_SECRET` if it is confidential).

- **Enabled only during a test run**: `windfire-restaurants` stays **disabled** in Keycloak (Enabled = Off) except while
  an e2e run is in progress, dev or prod (both log in through it). While it is disabled, nobody can use the password
  grant on it, even with the secret. Enable it just before a run and disable it right after:
  - Admin console: *Clients → windfire-restaurants → Settings*, turn the **Enabled** switch on (or off), then *Save*.
  - Command line, with `kcadm.sh` logged in to the realm's Keycloak:

    ```
    REALM=windfire-dev   # realm under test: windfire-dev for dev, windfire for prod
    ID=$(kcadm.sh get clients -r $REALM -q clientId=windfire-restaurants --fields id --format csv --noquotes)
    kcadm.sh update clients/$ID -r $REALM -s enabled=true    # before the run
    kcadm.sh update clients/$ID -r $REALM -s enabled=false   # after the run
    ```

  A run against the disabled client fails at the first login and the message says that the client may be disabled.

**Test users.** The tests log in as three users of the realm under test (`windfire-dev` for dev, `windfire` for
prod), which must exist in both realms. Each one has its client roles on
`windfire-restaurants-api`. Pass their passwords as `WF_READER_PASSWORD`, `WF_WRITER_PASSWORD` and
`WF_NOROLE_PASSWORD`, or type them when prompted:

| User (variable to change it) | Client role on `windfire-restaurants-api` | Used for |
|---|---|---|
| `windfire-reader` (`WF_READER_USER`) | `restaurants-reader` | reading; checks that a reader cannot write |
| `windfire-writer` (`WF_WRITER_USER`) | `restaurants-writer` | creating and deleting the `E2E-…` restaurants |
| `windfire-norole` (`WF_NOROLE_USER`) | none | checks that a user without an API role gets 403 |

`windfire-writer` exists only for the tests: the real `windfire` user is no longer used by them.

Without credentials the Keycloak, authorization and MongoDB tests cannot run: they are reported as skipped and
the summary warns that they were **not verified**. Add **`--strict`** to make them fail instead, so that a PASSED
run really means everything was checked (recommended before a deployment):

```
./run-tests.sh --env dev --strict
```

**The writer tests create and then delete restaurants named `E2E-<timestamp>…` in the MongoDB database of the
environment under test**; if a run is interrupted, whatever it created is deleted on exit. Dev and prod use
[separate clusters](#data-persistence-with-mongodb): `--env dev` writes only to the dev cluster, while a prod run
writes to (and cleans up in) the production data. So the tests are safe by default:

- **dev is the default** environment, in `run-tests.sh` (also without a terminal) and in `test/e2e-tests.sh`.
- **prod must be chosen explicitly**, with `--env prod`, `WF_ENV=prod` or option 2 of the menu. Before any test runs,
  you must then type `prod` to confirm. Without a terminal (CI, pipes) a prod run is refused unless
  `WF_CONFIRM_PROD=yes` is set.
- **a dev run never writes to a deployed backend**: if `WF_BASE_URL` does not point at localhost, the run stops with
  an error before any test.

Each run also makes
one deliberate wrong-password login for the reader user, which Keycloak records as a failed login.

Once the application is running, the [Swagger UI](#api-documentation-with-swagger-ui--openapi) at `/swagger-ui.html` can also be used to explore and call every endpoint interactively, supplying a Bearer token obtained from Keycloak via its "Authorize" button.
