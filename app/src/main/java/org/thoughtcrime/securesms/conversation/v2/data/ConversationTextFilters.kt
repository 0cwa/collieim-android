/*
 * Copyright 2026 Collie
 * SPDX-License-Identifier: AGPL-3.0-only
 */

package org.thoughtcrime.securesms.conversation.v2.data

/**
 * Literal, case-insensitive rules applied to the message body or caption displayed in a conversation.
 */
internal data class ConversationTextFilters(private val globalRules: String = "", private val chatRules: String = "") {
  private val phrases = sequenceOf(globalRules, chatRules)
    .flatMap { it.lineSequence() }
    .map(String::trim)
    .filter(String::isNotEmpty)
    .distinct()
    .toList()

  fun matchesMessage(body: CharSequence, captions: () -> Sequence<String>): Boolean {
    return phrases.isNotEmpty() && (matches(body) || captions().any(::matches))
  }

  fun matches(body: CharSequence): Boolean {
    return phrases.any { phrase -> body.contains(phrase, ignoreCase = true) }
  }
}
