package it.cookie.utils.network.user;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

// risposta del login: {"user": {...}, "token": "..."}
@JsonIgnoreProperties(ignoreUnknown = true)
public class LoginResponse {

    @JsonProperty("user")
    private user userData;

    @JsonProperty("token")
    private String token;

    public LoginResponse() {}

    public user getUserData() { return userData; }
    public void setUserData(user userData) { this.userData = userData; }

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }
}