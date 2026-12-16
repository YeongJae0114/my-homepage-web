package com.myhome.backend.domain.portfolio.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Getter
@Entity
@Table(name = "portfolio_advisor_messages")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AdvisorMessage {

	public enum Role { USER, ASSISTANT }

	public enum MessageStatus { READY, GENERATING, FAILED }

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private Long threadId;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private Role role;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private MessageStatus status;

	@Column(nullable = false, columnDefinition = "text")
	private String contentMarkdown;

	@Column(length = 60)
	private String modelName;

	@Column(length = 500)
	private String errorMessage;

	@Column(nullable = false, updatable = false)
	private Instant createdAt;

	@Column
	private Instant completedAt;

	public static AdvisorMessage userMessage(Long threadId, String question, Instant now) {
		AdvisorMessage msg = new AdvisorMessage();
		msg.threadId = threadId;
		msg.role = Role.USER;
		msg.status = MessageStatus.READY;
		msg.contentMarkdown = question.trim();
		msg.createdAt = now;
		msg.completedAt = now;
		return msg;
	}

	public static AdvisorMessage pendingAssistant(Long threadId, String modelName, Instant now) {
		AdvisorMessage msg = new AdvisorMessage();
		msg.threadId = threadId;
		msg.role = Role.ASSISTANT;
		msg.status = MessageStatus.GENERATING;
		msg.contentMarkdown = "";
		msg.modelName = modelName;
		msg.createdAt = now;
		return msg;
	}

	public void complete(String modelUsed, String markdown, Instant now) {
		if (modelUsed != null && !modelUsed.isBlank()) {
			this.modelName = modelUsed;
		}
		this.status = MessageStatus.READY;
		this.contentMarkdown = markdown == null ? "" : markdown.trim();
		this.errorMessage = null;
		this.completedAt = now;
	}

	public void fail(String error, Instant now) {
		this.status = MessageStatus.FAILED;
		this.errorMessage = error != null && error.length() > 500 ? error.substring(0, 500) : error;
		this.completedAt = now;
	}
}
