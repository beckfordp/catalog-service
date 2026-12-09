// SPDX-License-Identifier: MIT

package catalogservice

import cats.effect.Sync
import pureconfig.{ConfigReader, ConfigSource}

final case class PostgresConfig(
    host: String,
    port: Int,
    database: String,
    user: String,
    password: String
) derives ConfigReader

final case class RedisConfig(
    uri: String,
    listTtlSeconds: Int
) derives ConfigReader

/** Dev-only operator token for catalogue writes (ADR 0024, gluon ADM-16). */
final case class OperatorAuthConfig(
    token: Option[String],
    operatorId: String
) derives ConfigReader

final case class CatalogServiceConfig(
    port: Int,
    metricsPort: Int,
    serviceName: String,
    postgres: PostgresConfig,
    redis: RedisConfig,
    operatorAuth: OperatorAuthConfig
) derives ConfigReader

object CatalogServiceConfig {
  def load[F[_]: Sync]: F[CatalogServiceConfig] =
    Sync[F].delay(ConfigSource.default.loadOrThrow[CatalogServiceConfig])
}
