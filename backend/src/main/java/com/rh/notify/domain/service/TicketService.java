package com.rh.notify.domain.service;

import java.util.Optional;

import org.springframework.stereotype.Service;

import com.rh.notify.config.NotifyProperties;
import com.rh.notify.domain.model.TicketClaims;
import com.rh.notify.infra.redis.RedisTicketStore;
import com.rh.web3.AuthContext;

/** 签发/消费一次性 SSE 票据。 */
@Service
public class TicketService {

    public record Ticket(String ticket, int expiresIn) {
    }

    private final RedisTicketStore ticketStore;
    private final NotifyProperties properties;

    public TicketService(RedisTicketStore ticketStore, NotifyProperties properties) {
        this.ticketStore = ticketStore;
        this.properties = properties;
    }

    public Ticket issue(AuthContext auth) {
        String ticket =
            ticketStore.issue(new TicketClaims(auth.userId(), auth.role(), auth.terminal(), auth.sessionRef()));
        return new Ticket(ticket, properties.getTicketTtlSeconds());
    }

    public Optional<TicketClaims> consume(String ticket) {
        return ticketStore.consume(ticket);
    }
}
