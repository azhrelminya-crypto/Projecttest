package com.example.presentation.navigation

sealed class Screen(val route: String) {
    object Login : Screen("login")
    object GeneralAdmin : Screen("general_admin")
    object AdminManager : Screen("admin_manager")
    object Supervisor : Screen("supervisor")
    object GeneralSupervisor : Screen("general_supervisor")
}
