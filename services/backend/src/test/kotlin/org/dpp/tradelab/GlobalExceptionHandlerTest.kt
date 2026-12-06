package org.dpp.tradelab

import io.kotest.core.spec.style.FunSpec
import io.kotest.extensions.spring.SpringExtension
import org.dpp.tradelab.agent.exception.AgentUnavailableException
import org.dpp.tradelab.agent.exception.SessionPersistenceException
import org.dpp.tradelab.user.exception.DuplicateEmailException
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.test.annotation.DirtiesContext
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.content
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

@RestController
class DuplicateEmailTestController {
    @GetMapping("/test/duplicate-email")
    fun trigger(): String {
        throw DuplicateEmailException("An account with this email already exists.")
    }
}

@RestController
class AgentUnavailableTestController {
    @GetMapping("/test/agent-unavailable")
    fun trigger(): String {
        throw AgentUnavailableException("The AI assistant is temporarily unavailable.")
    }
}

@RestController
class SessionPersistenceTestController {
    @GetMapping("/test/session-persistence")
    fun trigger(): String {
        throw SessionPersistenceException()
    }
}

@RestController
class UnexpectedErrorTestController {
    @GetMapping("/test/unexpected-illegal-state")
    fun illegalState(): String {
        throw IllegalStateException("internal secret: balance of account 123 would be negative")
    }

    @GetMapping("/test/unexpected-runtime")
    fun runtime(): String {
        throw RuntimeException("jdbc:h2:file:./data/tradelab connection refused")
    }

    @GetMapping("/test/required-param")
    fun requiredParam(@RequestParam value: String): String = value

    @PostMapping("/test/json-body")
    fun jsonBody(@RequestBody body: Map<String, String>): Map<String, String> = body
}

@SpringBootTest
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class GlobalExceptionHandlerTest(@Autowired val mockMvc: MockMvc) : FunSpec() {

    override fun extensions() = listOf(SpringExtension)

    init {
        test("handleDuplicateEmail_duplicateEmailException_returns409WithErrorBody") {
            mockMvc.perform(get("/test/duplicate-email"))
                .andExpect(status().isConflict)
                .andExpect(jsonPath("\$.status").value(409))
                .andExpect(jsonPath("\$.error").value("Email already registered"))
                .andExpect(jsonPath("\$.details[0]").value("An account with this email already exists."))
        }

        test("handleAgentUnavailable_agentUnavailableException_returns503WithErrorBody") {
            mockMvc.perform(get("/test/agent-unavailable"))
                .andExpect(status().isServiceUnavailable)
                .andExpect(jsonPath("\$.status").value(503))
                .andExpect(jsonPath("\$.error").value("Assistant unavailable"))
                .andExpect(jsonPath("\$.details[0]").value("The AI assistant is temporarily unavailable."))
        }

        test("handleSessionPersistence_sessionPersistenceException_returns500WithErrorBody") {
            mockMvc.perform(get("/test/session-persistence"))
                .andExpect(status().isInternalServerError)
                .andExpect(jsonPath("\$.status").value(500))
                .andExpect(jsonPath("\$.error").value("Assistant persistence error"))
        }

        test("handleUnexpected_illegalStateException_returnsSanitized500WithoutLeakingMessage") {
            mockMvc.perform(get("/test/unexpected-illegal-state"))
                .andExpect(status().isInternalServerError)
                .andExpect(jsonPath("\$.status").value(500))
                .andExpect(jsonPath("\$.error").value("Internal server error"))
                .andExpect(jsonPath("\$.details[0]").value("An unexpected error occurred."))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret"))))
        }

        test("handleUnexpected_runtimeException_returnsSanitized500WithoutLeakingMessage") {
            mockMvc.perform(get("/test/unexpected-runtime"))
                .andExpect(status().isInternalServerError)
                .andExpect(jsonPath("\$.error").value("Internal server error"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("jdbc"))))
        }

        test("handleUnexpected_missingRequestParameter_returns400NotCatchAll500") {
            mockMvc.perform(get("/test/required-param"))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("\$.status").value(400))
                .andExpect(jsonPath("\$.error").value("Bad Request"))
        }

        test("handleUnexpected_unsupportedHttpMethod_returns405NotCatchAll500") {
            mockMvc.perform(post("/test/required-param"))
                .andExpect(status().isMethodNotAllowed)
                .andExpect(jsonPath("\$.status").value(405))
        }

        test("handleUnexpected_malformedJsonBody_returns400NotCatchAll500") {
            mockMvc.perform(post("/test/json-body").contentType(MediaType.APPLICATION_JSON).content("{not json"))
                .andExpect(status().isBadRequest)
                .andExpect(jsonPath("\$.status").value(400))
        }
    }
}
