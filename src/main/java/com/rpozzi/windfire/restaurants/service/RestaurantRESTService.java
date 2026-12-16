package com.rpozzi.windfire.restaurants.service;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.ArraySchema;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import com.rpozzi.windfire.restaurants.entities.Restaurant;
import jakarta.validation.Valid;

@RestController
@Tag(name = "Restaurants", description = "Operations for managing restaurants")
public class RestaurantRESTService {
	private static final Logger logger = LoggerFactory.getLogger(RestaurantRESTService.class);
	@Autowired
	private RestaurantService restaurantService;

	@Operation(summary = "Get all restaurants", description = "Returns the list of all restaurants")
	@ApiResponses({
		@ApiResponse(responseCode = "200", description = "Successful operation",
				content = @Content(array = @ArraySchema(schema = @Schema(implementation = Restaurant.class)))),
		@ApiResponse(responseCode = "401", description = "Unauthorized - missing or invalid Bearer token", content = @Content)
	})
	@GetMapping("/restaurants")
	public Iterable<Restaurant> findAllRestaurants() {
		logger.info("GET /restaurants");
		Iterable<Restaurant> restaurants = restaurantService.findAllRestaurants();
		return restaurants;
	}

	@Operation(summary = "Get restaurant by ID", description = "Returns a single restaurant identified by its ID")
	@ApiResponses({
		@ApiResponse(responseCode = "200", description = "Successful operation",
				content = @Content(schema = @Schema(implementation = Restaurant.class))),
		@ApiResponse(responseCode = "401", description = "Unauthorized - missing or invalid Bearer token", content = @Content),
		@ApiResponse(responseCode = "404", description = "Restaurant not found", content = @Content)
	})
	@GetMapping("/restaurants/{id}")
	public Restaurant findRestaurantById(
			@Parameter(description = "ID of the restaurant to retrieve", required = true) @PathVariable String id) {
		logger.info("GET /restaurants/" + id);
		Restaurant restaurant = restaurantService.findRestaurantById(id);
		return restaurant;
	}

	@Operation(summary = "Create a new restaurant", description = "Adds a new restaurant to the database")
	@ApiResponses({
		@ApiResponse(responseCode = "200", description = "Restaurant created successfully",
				content = @Content(schema = @Schema(implementation = Restaurant.class))),
		@ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
		@ApiResponse(responseCode = "401", description = "Unauthorized - missing or invalid Bearer token", content = @Content)
	})
	@PostMapping("/restaurants")
	public Restaurant addRestaurant(
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					description = "Restaurant object to be created", required = true,
					content = @Content(schema = @Schema(implementation = Restaurant.class)))
			@Valid @RequestBody Restaurant restaurant) {
		logger.info("POST /restaurants");
		// Ignore any client-supplied id so a POST always inserts and never overwrites an existing document
		restaurant.setId(null);
		Restaurant newRestaurant = restaurantService.addRestaurant(restaurant);
		return newRestaurant;
	}

	@Operation(summary = "Update a restaurant", description = "Replaces all the fields of the restaurant identified by its ID")
	@ApiResponses({
		@ApiResponse(responseCode = "200", description = "Restaurant updated successfully",
				content = @Content(schema = @Schema(implementation = Restaurant.class))),
		@ApiResponse(responseCode = "400", description = "Invalid request body", content = @Content),
		@ApiResponse(responseCode = "401", description = "Unauthorized - missing or invalid Bearer token", content = @Content),
		@ApiResponse(responseCode = "403", description = "Forbidden - the restaurants-writer role is required", content = @Content),
		@ApiResponse(responseCode = "404", description = "Restaurant not found", content = @Content)
	})
	@PutMapping("/restaurants/{id}")
	public Restaurant updateRestaurant(
			@Parameter(description = "ID of the restaurant to update", required = true) @PathVariable String id,
			@io.swagger.v3.oas.annotations.parameters.RequestBody(
					description = "Restaurant object that replaces the stored one; an id in the body is ignored", required = true,
					content = @Content(schema = @Schema(implementation = Restaurant.class)))
			@Valid @RequestBody Restaurant restaurant) {
		logger.info("PUT /restaurants/" + id);
		return restaurantService.updateRestaurant(id, restaurant);
	}

	@Operation(summary = "Delete a restaurant", description = "Removes a restaurant from the database by its ID")
	@ApiResponses({
		@ApiResponse(responseCode = "200", description = "Restaurant deleted successfully", content = @Content),
		@ApiResponse(responseCode = "401", description = "Unauthorized - missing or invalid Bearer token", content = @Content),
		@ApiResponse(responseCode = "404", description = "Restaurant not found", content = @Content)
	})
	@DeleteMapping("/restaurants/{id}")
	public void removeRestaurant(
			@Parameter(description = "ID of the restaurant to delete", required = true) @PathVariable String id) {
		logger.info("DELETE /restaurants/" + id);
		Restaurant restaurant = new Restaurant();
		restaurant.setId(id);
		restaurantService.removeRestaurant(restaurant);
	}

}