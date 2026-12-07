
package com.vertex.harbour.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection

object DatabaseFactory {

    private lateinit var dataSource: HikariDataSource

    fun initialize() {
        val config = HikariConfig().apply {
            jdbcUrl = System.getenv("DB_URL")
                ?: "jdbc:mysql://localhost:3306/harbour_db"

            username = System.getenv("DB_USER")
                ?: "root"

            password = System.getenv("DB_PASSWORD")
                ?: error("DB_PASSWORD environment variable is missing")

            driverClassName = "com.mysql.cj.jdbc.Driver"

            maximumPoolSize = 10
            minimumIdle = 2
            connectionTimeout = 30000
        }

        dataSource = HikariDataSource(config)
    }

    fun getConnection(): Connection {
        check(::dataSource.isInitialized) {
            "DatabaseFactory has not been initialized"
        }

        return dataSource.connection
    }

    fun close() {
        if (::dataSource.isInitialized) {
            dataSource.close()
        }
    }
}
