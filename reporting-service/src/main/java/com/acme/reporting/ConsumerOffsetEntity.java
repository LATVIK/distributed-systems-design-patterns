package com.acme.reporting;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "consumer_offset")
public class ConsumerOffsetEntity {

    @Id
    @Column(name = "consumer", nullable = false, length = 64)
    private String consumer;

    @Column(name = "last_id", nullable = false)
    private long lastId;

    protected ConsumerOffsetEntity() {
    }

    public ConsumerOffsetEntity(String consumer, long lastId) {
        this.consumer = consumer;
        this.lastId = lastId;
    }

    public String getConsumer() {
        return consumer;
    }

    public long getLastId() {
        return lastId;
    }
}
